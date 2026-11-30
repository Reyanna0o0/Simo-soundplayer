package io.github.reyanna.simo.ui

/** A picker closing is not cancellation. A target survives until result delivery or explicit cancel. */
class MediaSelectionSession<T> {
    data class Request<T>(val id: Long, val target: T)
    private var generation = 0L
    var active: Request<T>? = null; private set
    @Synchronized fun begin(target: T): Request<T>? {
        if (active != null) return null
        return Request(++generation, target).also { active = it }
    }
    @Synchronized fun isCurrent(request: Request<T>): Boolean = active?.id == request.id
    @Synchronized fun complete(request: Request<T>): T? {
        if (!isCurrent(request)) return null
        active = null
        return request.target
    }
    @Synchronized fun cancel(request: Request<T>? = active) {
        if (request?.id == active?.id) { generation++; active = null }
    }
}
