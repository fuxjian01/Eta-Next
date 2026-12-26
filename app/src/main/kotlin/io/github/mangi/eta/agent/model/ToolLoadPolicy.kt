package io.github.mangi.eta.agent.model

/**
 * 工具按需加载（1.5.2）：闲聊只带核心工具+精简系统提示，
 * 任务才全带。此前每轮闲聊也带 79 个工具定义（约 27.4K token）
 * 与 12.3K 系统提示，纯浪费。
 *
 * 判定保守：带图、历史含工具调用、命中任务关键词、长文本一律全量；普通历史（纯对话）不阻断闲聊精简，分工开启也不阻断；
 * 只有明显闲聊/简单问答才走核心集。核心集含 load_tools 元工具，
 * 模型发现需要更多能力时调用它，下一轮自动补齐全量工具（只增不减，
 * 不破坏请求前缀缓存的既有机制）。
 */
internal object ToolLoadPolicy {
    const val LOAD_TOOLS = "load_tools"

    val CORE_TOOLS: Set<String> = setOf(
        LOAD_TOOLS,
        "get_current_context",
        "web_search",
        "fetch_url",
        "memory_get",
        "memory_write",
        "ask_user_question",
        // Eta：GitHub 技能发现/安装工具不按提示词关键词门控，闲聊也要始终可见。
        "skills_list_curated",
        "skills_inspect_github",
        "skills_install_from_github",
        // 开放式 UI 原版常驻可用：闲聊物理/几何问题也能直接插卡，不必先 load_tools。
        "show_widget",
        // 2.2.0：GUI 基础工具常驻核心集，按需加载判定漏判时也不缺失。
        "launch_app",
        "search_apps",
        "observe_screen",
        "tap",
        "swipe",
        "press_key",
        "type_text",
    )

    private val TASK_KEYWORDS = listOf(
        "打开", "启动", "安装", "卸载", "下载", "删除", "修改", "编辑", "创建", "新建",
        "运行", "执行", "命令", "终端", "文件", "代码", "构建", "编译", "脚本", "截图",
        "点击", "滑动", "输入", "发送", "搜索手机", "应用", "软件", "设置", "权限",
        "虚拟屏", "浏览器", "网址", "链接", "http", "www.", "生成图片", "生图", "画一",
        "视频", "定时", "提醒", "闹钟", "日程", "备份", "恢复", "导出", "导入",
        "分析", "检查", "自检", "测试", "修复", "优化", "移植", "逆向", "apk",
        "抖音", "微信", "淘宝", "京东", "美团", "小红书", "支付宝", "b站",
        "帮我", "请你", "去做", "做一下", "弄一下", "搞一下", "处理", "整理",
        "记住", "记一下", "查一下手机", "看看手机", "我的手机", "通知", "短信",
        "相册", "照片", "联系人", "通话", "位置", "定位", "余额", "积分", "签到",
        "夸克", "网盘", "转存", "quark", "蓝奏", "123云盘", "115", "迅雷", "百度网盘",
        "提取码", "分享链接", "pan.quark", "lanzou", "123pan",
        "抛物线", "函数图像", "几何", "物理题", "模拟", "图表", "可视化", "拖动", "角度", "轨迹", "概率", "算法演示",
    )

    fun isCasualChat(
        prompt: String,
        hasImages: Boolean,
        historyHasToolCalls: Boolean,
        commanderActive: Boolean,
        roleplayActive: Boolean,
    ): Boolean {
        // 1.5.8：分工开启不再一票否决闲聊精简——你好不需要指挥官全量工具面，
        // 需要任务能力时 load_tools 下一轮补齐且仍走指挥官过滤。
        if (hasImages || historyHasToolCalls || roleplayActive) return false
        val text = prompt.trim()
        if (text.isEmpty() || text.length > 120) return false
        val lower = text.lowercase()
        return TASK_KEYWORDS.none { lower.contains(it) }
    }
}
