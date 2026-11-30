package io.github.reyanna.simo.ui.components

import io.github.reyanna.simo.spatial.SpatialDepthEngine

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.SurfaceTexture
import android.opengl.EGL14
import android.opengl.EGLConfig
import android.opengl.EGLContext
import android.opengl.EGLDisplay
import android.opengl.EGLSurface
import android.opengl.GLES20.*
import android.opengl.GLUtils
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.view.TextureView
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.currentStateAsState
import coil3.compose.AsyncImage
import io.github.reyanna.simo.data.CallFraming
import io.github.reyanna.simo.ui.components.SpatialDepthField
import io.github.reyanna.simo.ui.components.SpatialPose
import io.github.reyanna.simo.ui.components.SpatialPoseTracker
import kotlinx.coroutines.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** GLES2 works on Android 10; only a real model output enables depth-dependent movement. */
@Composable
fun SpatialArtwork(model: Any, framing: CallFraming, modifier: Modifier, fill: Boolean = false,
    enabled: Boolean = true, onFailure: (String) -> Unit = {}) {
    val context = LocalContext.current
    val lifecycle by LocalLifecycleOwner.current.lifecycle.currentStateAsState()
    var data by remember(model) { mutableStateOf<SpatialRenderData?>(null) }
    var view by remember { mutableStateOf<SpatialTextureView?>(null) }
    var failed by remember(model) { mutableStateOf(false) }
    val errorCallback by rememberUpdatedState(onFailure)
    val moving = enabled && !failed && lifecycle.isAtLeast(Lifecycle.State.RESUMED) && ValueAnimator.areAnimatorsEnabled()
    LaunchedEffect(model, enabled) {
        if (!enabled) return@LaunchedEffect
        try {
            val artwork = SpatialDepthEngine.load(context, model)
            val smoothed = withContext(Dispatchers.Default) { artwork.depth.smoothed() }
            data = SpatialRenderData(artwork.image, artwork.depth, ByteArray(smoothed.size) { (smoothed[it] * 255).toInt().coerceIn(0, 255).toByte() })
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (failure: Exception) { failed = true; errorCallback(failure.localizedMessage ?: "空间效果暂不可用。") }
        catch (failure: LinkageError) { failed = true; errorCallback("设备无法载入景深运行库。") }
        catch (failure: OutOfMemoryError) { failed = true; errorCallback("可用内存不足，暂时显示原图。") }
    }
    Box(modifier) {
        val loaded = data
        if (loaded == null || failed || !enabled) AsyncImage(model, null, Modifier.fillMaxSize().graphicsLayer {
            scaleX = framing.zoom.toFloat(); scaleY = framing.zoom.toFloat()
            translationX = (framing.offsetX * size.width / 2).toFloat()
            translationY = (framing.offsetY * size.height / 2).toFloat()
        }, contentScale = if (fill) ContentScale.Crop else ContentScale.Fit)
        else AndroidView(factory = { ctx -> SpatialTextureView(ctx) { message -> failed = true; errorCallback(message) }.also { view = it } },
            modifier = Modifier.fillMaxSize(), update = { it.show(loaded, framing, fill, moving) },
            onRelease = { it.dispose(); if (view === it) view = null })
    }
}

private data class SpatialRenderData(val bitmap: Bitmap, val depth: SpatialDepthField, val smoothed: ByteArray)

private class SpatialTextureView(context: Context, private val failure: (String) -> Unit) : TextureView(context), TextureView.SurfaceTextureListener {
    private val thread = HandlerThread("SimoSpatialGL").apply { start() }
    private val worker = Handler(thread.looper)
    private val main = Handler(Looper.getMainLooper())
    private var eglDisplay: EGLDisplay = EGL14.EGL_NO_DISPLAY
    private var eglContext: EGLContext = EGL14.EGL_NO_CONTEXT
    private var surface: EGLSurface = EGL14.EGL_NO_SURFACE
    private var program = 0
    private var imageTexture = 0
    private var depthTexture = 0
    private var current: SpatialRenderData? = null
    private var requested: SpatialRenderData? = null
    private var frame = CallFraming()
    private var fill = false
    private var viewportWidth = 1
    private var viewportHeight = 1
    private var pose = SpatialPose()
    @Volatile private var disposed = false
    private val vertices = ByteBuffer.allocateDirect(16 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer().apply {
        put(floatArrayOf(-1f,-1f,0f,1f, 1f,-1f,1f,1f, -1f,1f,0f,0f, 1f,1f,1f,0f)); position(0)
    }
    private val tracker = SpatialPoseTracker(context, { display?.rotation ?: android.view.Surface.ROTATION_0 }) { next ->
        worker.post { pose = next; drawSafely() }
    }
    init { isOpaque = false; surfaceTextureListener = this }
    fun show(data: SpatialRenderData, framing: CallFraming, crop: Boolean, moving: Boolean) {
        if (disposed) return
        if (moving) tracker.start() else tracker.stop()
        worker.post { requested = data; frame = framing; fill = crop; if (!moving) pose = SpatialPose(); upload(); drawSafely() }
    }
    override fun onSurfaceTextureAvailable(texture: SurfaceTexture, width: Int, height: Int) { worker.post {
        if (disposed) return@post
        runCatching { initialize(texture); viewportWidth = width.coerceAtLeast(1); viewportHeight = height.coerceAtLeast(1); upload(); draw() }.onFailure(::report)
    } }
    override fun onSurfaceTextureSizeChanged(texture: SurfaceTexture, width: Int, height: Int) { worker.post { viewportWidth = width.coerceAtLeast(1); viewportHeight = height.coerceAtLeast(1); drawSafely() } }
    override fun onSurfaceTextureUpdated(texture: SurfaceTexture) = Unit
    override fun onSurfaceTextureDestroyed(texture: SurfaceTexture): Boolean { worker.post { releaseGL(); texture.release() }; return false }
    fun dispose() { if (disposed) return; disposed = true; tracker.stop(); worker.post { releaseGL(); requested = null; current = null; thread.quitSafely() } }
    private fun report(error: Throwable) { releaseGL(); main.post { if (!disposed) { tracker.stop(); failure(error.localizedMessage ?: "空间效果渲染失败。") } } }
    private fun drawSafely() { if (!disposed) runCatching { draw() }.onFailure(::report) }
    private fun initialize(texture: SurfaceTexture) {
        releaseGL()
        eglDisplay = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY)
        check(eglDisplay != EGL14.EGL_NO_DISPLAY && EGL14.eglInitialize(eglDisplay, IntArray(2), 0, IntArray(2), 1)) { "无法初始化图形显示。" }
        val configs = arrayOfNulls<EGLConfig>(1); val count = IntArray(1)
        check(EGL14.eglChooseConfig(eglDisplay, intArrayOf(EGL14.EGL_RED_SIZE,8,EGL14.EGL_GREEN_SIZE,8,EGL14.EGL_BLUE_SIZE,8,EGL14.EGL_ALPHA_SIZE,8,
            EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_SURFACE_TYPE,EGL14.EGL_WINDOW_BIT,EGL14.EGL_NONE), 0, configs,0,1,count,0) && count[0] > 0)
        eglContext = EGL14.eglCreateContext(eglDisplay,configs[0],EGL14.EGL_NO_CONTEXT,intArrayOf(EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE),0)
        surface = EGL14.eglCreateWindowSurface(eglDisplay,configs[0],texture,intArrayOf(EGL14.EGL_NONE),0)
        check(eglContext != EGL14.EGL_NO_CONTEXT && surface != EGL14.EGL_NO_SURFACE && EGL14.eglMakeCurrent(eglDisplay,surface,surface,eglContext))
        val vertex = compile(GL_VERTEX_SHADER, VERTEX); val fragment = compile(GL_FRAGMENT_SHADER, FRAGMENT)
        program = glCreateProgram(); glAttachShader(program,vertex); glAttachShader(program,fragment); glLinkProgram(program)
        val status = IntArray(1); glGetProgramiv(program,GL_LINK_STATUS,status,0); val log = glGetProgramInfoLog(program)
        glDeleteShader(vertex); glDeleteShader(fragment); check(status[0] != 0) { log }
    }
    private fun compile(kind: Int, source: String): Int {
        val shader = glCreateShader(kind); glShaderSource(shader,source); glCompileShader(shader)
        val status=IntArray(1); glGetShaderiv(shader,GL_COMPILE_STATUS,status,0)
        if(status[0] == 0) { val message=glGetShaderInfoLog(shader); glDeleteShader(shader); error(message) }; return shader
    }
    private fun upload() {
        if (program == 0) return
        val data=requested ?: return
        if (current === data) return
        if (imageTexture != 0) glDeleteTextures(2,intArrayOf(imageTexture,depthTexture),0)
        val textures=IntArray(2); glGenTextures(2,textures,0); imageTexture=textures[0]; depthTexture=textures[1]
        for(texture in textures) { glBindTexture(GL_TEXTURE_2D,texture); glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MIN_FILTER,GL_LINEAR); glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_MAG_FILTER,GL_LINEAR); glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_S,GL_CLAMP_TO_EDGE); glTexParameteri(GL_TEXTURE_2D,GL_TEXTURE_WRAP_T,GL_CLAMP_TO_EDGE) }
        glBindTexture(GL_TEXTURE_2D,imageTexture); GLUtils.texImage2D(GL_TEXTURE_2D,0,data.bitmap,0)
        val bytes=ByteBuffer.allocateDirect(data.smoothed.size).put(data.smoothed).apply { position(0) }
        glBindTexture(GL_TEXTURE_2D,depthTexture); glPixelStorei(GL_UNPACK_ALIGNMENT,1)
        glTexImage2D(GL_TEXTURE_2D,0,GL_LUMINANCE,data.depth.width,data.depth.height,0,GL_LUMINANCE,GL_UNSIGNED_BYTE,bytes)
        check(glGetError() == GL_NO_ERROR) { "无法准备空间效果纹理。" }; current=data
    }
    private fun draw() {
        if(program == 0 || surface == EGL14.EGL_NO_SURFACE) return
        val data=current ?: return
        glViewport(0,0,viewportWidth,viewportHeight); glClearColor(0f,0f,0f,0f); glClear(GL_COLOR_BUFFER_BIT); glUseProgram(program)
        val p=glGetAttribLocation(program,"aPosition"); val uv=glGetAttribLocation(program,"aUV")
        vertices.position(0); glVertexAttribPointer(p,2,GL_FLOAT,false,16,vertices); glEnableVertexAttribArray(p)
        vertices.position(2); glVertexAttribPointer(uv,2,GL_FLOAT,false,16,vertices); glEnableVertexAttribArray(uv)
        glActiveTexture(GL_TEXTURE0); glBindTexture(GL_TEXTURE_2D,imageTexture); glUniform1i(glGetUniformLocation(program,"uImage"),0)
        glActiveTexture(GL_TEXTURE1); glBindTexture(GL_TEXTURE_2D,depthTexture); glUniform1i(glGetUniformLocation(program,"uDepth"),1)
        val sx=viewportWidth.toFloat()/data.bitmap.width; val sy=viewportHeight.toFloat()/data.bitmap.height
        val crop=when(frame.contentMode) { "fill" -> true; "fit" -> false; else -> fill }
        val scale=(if(crop) maxOf(sx,sy) else minOf(sx,sy))*frame.zoom.toFloat().coerceIn(.25f,5f)
        val w=data.bitmap.width*scale; val h=data.bitmap.height*scale
        val x=(viewportWidth-w)/2+frame.offsetX.toFloat()*viewportWidth/2; val y=(viewportHeight-h)/2+frame.offsetY.toFloat()*viewportHeight/2
        glUniform4f(glGetUniformLocation(program,"uRect"),x,y,w,h)
        glUniform2f(glGetUniformLocation(program,"uViewport"),viewportWidth.toFloat(),viewportHeight.toFloat())
        glUniform2f(glGetUniformLocation(program,"uImageSize"),data.bitmap.width.toFloat(),data.bitmap.height.toFloat())
        glUniform2f(glGetUniformLocation(program,"uPose"),pose.x,pose.y)
        glUniform1f(glGetUniformLocation(program,"uBlurEdge"),if(frame.fillMode == "blur") 1f else 0f)
        glDrawArrays(GL_TRIANGLE_STRIP,0,4); glDisableVertexAttribArray(p); glDisableVertexAttribArray(uv)
        check(glGetError() == GL_NO_ERROR && EGL14.eglSwapBuffers(eglDisplay,surface)) { "空间效果绘制失败。" }
    }
    private fun releaseGL() {
        if(eglDisplay == EGL14.EGL_NO_DISPLAY) return
        if(program != 0) glDeleteProgram(program)
        if(imageTexture != 0) glDeleteTextures(2,intArrayOf(imageTexture,depthTexture),0)
        EGL14.eglMakeCurrent(eglDisplay,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT)
        if(surface != EGL14.EGL_NO_SURFACE) EGL14.eglDestroySurface(eglDisplay,surface)
        if(eglContext != EGL14.EGL_NO_CONTEXT) EGL14.eglDestroyContext(eglDisplay,eglContext)
        EGL14.eglTerminate(eglDisplay); EGL14.eglReleaseThread()
        eglDisplay=EGL14.EGL_NO_DISPLAY; surface=EGL14.EGL_NO_SURFACE; eglContext=EGL14.EGL_NO_CONTEXT; program=0; imageTexture=0; depthTexture=0; current=null
    }
    companion object {
        private const val VERTEX="""attribute vec2 aPosition; attribute vec2 aUV; varying vec2 vUV; void main(){vUV=aUV;gl_Position=vec4(aPosition,0.0,1.0);}"""
        private const val FRAGMENT="""
            precision highp float;
            varying vec2 vUV;
            uniform sampler2D uImage; uniform sampler2D uDepth;
            uniform vec4 uRect; uniform vec2 uViewport; uniform vec2 uImageSize; uniform vec2 uPose; uniform float uBlurEdge;
            float smooth5(float x){float t=clamp(x,0.0,1.0);return t*t*t*(t*(t*6.0-15.0)+10.0);}
            vec4 warped(vec2 uv){
                vec2 base=(uv-0.5)/1.06+0.5;
                float depth=texture2D(uDepth,clamp(base,0.0,1.0)).r;
                vec2 pose=floor(clamp(uPose,-1.0,1.0)*300.0+0.5)/300.0;
                vec2 shift=pose*min(uImageSize.x,uImageSize.y)*0.04*(depth-0.5)/uImageSize;
                return texture2D(uImage,clamp(base+shift,0.0,1.0));
            }
            void main(){
                vec2 p=vUV*uViewport; vec2 uv=(p-uRect.xy)/uRect.zw;
                float scale=min(uViewport.x/390.0,uViewport.y/844.0);
                vec2 nearEdge=min(p-uRect.xy,uRect.xy+uRect.zw-p);
                bool inside=uv.x>=0.0 && uv.x<=1.0 && uv.y>=0.0 && uv.y<=1.0;
                if(uBlurEdge<0.5){gl_FragColor=inside?warped(uv):vec4(0.0,0.0,0.0,1.0);return;}
                float inner=max(1.0,min(32.0*scale,min(uRect.z,uRect.w)*0.23));float outer=104.0*scale;
                float detail=1.0;float opacity=1.0;
                if(uRect.x>1.0){detail*=smooth5((p.x-uRect.x)/inner);opacity*=smooth5((p.x-uRect.x+outer)/(inner+outer));}
                if(uRect.y>1.0){detail*=smooth5((p.y-uRect.y)/inner);opacity*=smooth5((p.y-uRect.y+outer)/(inner+outer));}
                if(uRect.x+uRect.z<uViewport.x-1.0){detail*=smooth5((uRect.x+uRect.z-p.x)/inner);opacity*=smooth5((uRect.x+uRect.z-p.x+outer)/(inner+outer));}
                if(uRect.y+uRect.w<uViewport.y-1.0){detail*=smooth5((uRect.y+uRect.w-p.y)/inner);opacity*=smooth5((uRect.y+uRect.w-p.y+outer)/(inner+outer));}
                vec2 stepUV=vec2(20.0*scale)/uRect.zw;vec4 blur=vec4(0.0);float total=0.0;
                for(int y=-2;y<=2;y++){for(int x=-2;x<=2;x++){float weight=exp(-0.5*float(x*x+y*y));blur+=warped(clamp(uv+vec2(float(x),float(y))*stepUV,0.0,1.0))*weight;total+=weight;}}
                vec4 color=mix(blur/total,warped(uv),detail);gl_FragColor=vec4(color.rgb*opacity,color.a*opacity);
            }
        """
    }
}
