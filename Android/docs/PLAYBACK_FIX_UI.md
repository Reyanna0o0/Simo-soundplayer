# Beta 3 播放修复界面检查

以下是实际 Android Compose 控件在 Robolectric 宿主上的渲染，不是安卓真机截图。测试通过实际按钮验证端点微调与边界禁用，并验证普通播放器只显示译文时在句间、片尾与片头的内容。

![320dp 普通字体的摘取时间微调](images/beta3/clip-nudges-320-normal.png)

![320dp 最大字体的摘取时间微调](images/beta3/clip-nudges-320-max.png)

![普通播放器在字幕间隙保留译文](images/beta3/resume-compact-subtitle-gap.png)

试听控制器的中断、重复试听、过期回调、音频焦点失败与重试由测试替身覆盖；真实出声与来电恢复仍需设备验收。[构建报告](BUILD_REPORT.md)
