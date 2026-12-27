package com.wxn.bookread.ui.delegate

import android.content.Context
import android.graphics.Canvas
import android.os.SystemClock
import android.view.MotionEvent
import android.view.animation.DecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.widget.Scroller
import androidx.annotation.CallSuper
import com.wxn.base.util.Logger
import com.wxn.bookread.ui.ContentView
import com.wxn.bookread.ui.PageView
import kotlin.math.abs

abstract class PageDelegate(protected val pageView: PageView) {

    protected val context: Context = pageView.context

    //起始点
    protected val startX: Float get() = pageView.startX
    protected val startY: Float get() = pageView.startY

    //上一个触碰点
    protected val lastX: Float get() = pageView.lastX
    protected val lastY: Float get() = pageView.lastY

    //触碰点
    protected val touchX: Float get() = pageView.touchX
    protected val touchY: Float get() = pageView.touchY

    protected val nextPage: ContentView get() = pageView.nextPage
    protected val curPage: ContentView get() = pageView.curPage
    protected val prevPage: ContentView get() = pageView.prevPage

    protected var viewWidth: Int = pageView.width
    protected var viewHeight: Int = pageView.height

    open fun clearBitmapCache() {}

    protected var lastActionDown = 0L

    protected val scroller: Scroller by lazy {
        Scroller(pageView.context, DecelerateInterpolator())
    }


    var isMoved = false

    var noNext = true

    //移动方向
    var mDirection = Direction.NONE

    var isCancel = false

    var isRunning = false

    var isStarted = false

    var isDeprecatedAction = false

    /** 最近一次动画 / 手势起止的时间（uptime），用于判断状态位是否"卡死"。 */
    private var lastActivityTime = 0L

    /**
     * 每次 ACTION_DOWN 到达时、在委托处理之前调用。
     *
     * 一个新的 DOWN 意味着上一次手势一定已经结束，此时：
     * 1. [isDeprecatedAction] 只对"当前手势"有意义，必须清掉；否则轻点（UP 不会转发给委托）
     *    之后遗留的 true 会让下一次滑动被整个吞掉；
     * 2. 若 [isRunning]/[isMoved]/[isStarted] 仍为 true，但 scroller 已停止且距离上次活动超过
     *    [STUCK_THRESHOLD_MS]，说明状态位卡死（动画早已结束，却没有走到复位路径）。
     *    委托会因为这些状态位把之后所有的滑动 / 点击翻页都判为"动画进行中"而忽略，表现为
     *    "只能点中间呼出菜单，永远翻不了页"。这里强制复位并记录日志。
     */
    fun recoverStateOnDown() {
        val now = SystemClock.uptimeMillis()

        // 情形 A：翻页动画时间已到，但"收尾帧"没有被执行（computeScroll 里的 invalidate 偶发丢帧时，
        // 动画停在最后一帧，onAnimStop / fillPage 永远不会被调用，isStarted/isRunning 一直为 true，
        // 之后所有滑动与点击翻页都被当作"动画进行中"忽略）。此处手动把动画推进到结束并走正常收尾路径。
        if (isStarted && (scroller.isFinished || scroller.timePassed() >= scroller.duration)) {
            Logger.w(
                "${this.javaClass.simpleName}::recoverStateOnDown finishing pending anim " +
                    "finished=${scroller.isFinished} passed=${scroller.timePassed()} duration=${scroller.duration} " +
                    "isCancel=$isCancel dir=$mDirection"
            )
            var guard = 0
            while (isStarted && guard++ < 3) scroll()
            isRunning = false
            isMoved = false
        }

        val animating = !scroller.isFinished
        // 情形 B：状态位残留（isRunning / isMoved 为 true，但没有任何动画在跑）。
        val stuck = (isRunning || isMoved || isStarted) && !animating &&
            now - lastActivityTime > STUCK_THRESHOLD_MS
        if (stuck || isDeprecatedAction) {
            Logger.w(
                "${this.javaClass.simpleName}::recoverStateOnDown stuck=$stuck " +
                    "isRunning=$isRunning isMoved=$isMoved isStarted=$isStarted " +
                    "isDeprecatedAction=$isDeprecatedAction animating=$animating " +
                    "idleMs=${now - lastActivityTime} dir=$mDirection"
            )
            isDeprecatedAction = false
            if (stuck) {
                isRunning = false
                isMoved = false
                isStarted = false
                isCancel = false
                mDirection = Direction.NONE
            }
        }
        lastActivityTime = now
    }

    private var selectedOnDown = false

    init {
        curPage.resetPageOffset()
    }

    /***
     *
     */
    open fun fling(
        startX: Int, startY: Int, velocityX: Int, velocityY: Int,
        minX: Int, maxX: Int, minY: Int, maxY: Int
    ) {
        lastActivityTime = SystemClock.uptimeMillis()
        scroller.fling(startX, startY, velocityX, velocityY, minX, maxX, minY, maxY)
        isRunning = true
        isStarted = true
        pageView.invalidate()
    }

    /**
     * 开始滚动，
     */
    protected fun startScroll(startX: Int, startY: Int, dx: Int, dy: Int, animationSpeed: Int) {
        lastActivityTime = SystemClock.uptimeMillis()
        val duration = if (dx != 0) {
            (animationSpeed * abs(dx)) / viewWidth
        } else {
            (animationSpeed * abs(dy)) / viewHeight
        }
        scroller.startScroll(startX, startY, dx, dy, duration)
        isRunning = true
        isStarted = true
        pageView.invalidate()
    }

    /***
     * 停止滚动
     */
    protected fun stopScroll() {
        isStarted = false
        lastActivityTime = SystemClock.uptimeMillis()
        pageView.post {
            isMoved = false
            isRunning = false
            pageView.invalidate()
        }
    }

    open fun setViewSize(width: Int, height: Int) {
        viewWidth = width
        viewHeight = height
    }

    fun scroll() {
        if (scroller.computeScrollOffset()) {
            pageView.setTouchPoint(scroller.currX.toFloat(), scroller.currY.toFloat())
            // computeScroll 内部的 invalidate() 可能被吞掉（最后一帧丢失 → 动画收尾不执行），
            // 用 postInvalidateOnAnimation 保证下一帧一定到来。
            pageView.postInvalidateOnAnimation()
        } else if (isStarted) {
            onAnimStop()
            stopScroll()
        }
    }

    open fun onScroll() = Unit

    abstract fun abortAnim()

    abstract fun onAnimStart(animationSpeed: Int) //scroller start

    abstract fun onDraw(canvas: Canvas) //绘制

    abstract fun onAnimStop() //scroller finish

    abstract fun nextPageByAnim(animationSpeed: Int)

    abstract fun prevPageByAnim(animationSpeed: Int)

    @CallSuper
    open fun setDirection(direction: Direction) {
        mDirection = direction
    }

    /**
     * 触摸事件处理
     */
    abstract fun onTouch(event: MotionEvent)

    open fun startMove() {

    }

    /**
     * 按下
     */
    fun onDown() {
        //是否移动
        isMoved = false
        //是否存在下一章
        noNext = false
        //是否正在执行动画
        isRunning = false
        //取消
        isCancel = false
        //是下一章还是前一章
        setDirection(Direction.NONE)
    }

    /**
     * 判断是否有上一页
     */
    fun hasPrev(): Boolean {
        val hasPrev = pageView.dataProvider?.pageFactory?.hasPrev() == true
        return hasPrev
    }

    /**
     * 判断是否有下一页
     */
    fun hasNext(): Boolean {
        val hasNext = pageView.dataProvider?.pageFactory?.hasNext() == true
        return hasNext
    }

    open fun onBgChanged(backgroundColor: Int) {

    }


    open fun onDestroy() {
    }

    companion object {
        private const val STUCK_THRESHOLD_MS = 600L
    }

    enum class Direction {
        NONE, PREV, NEXT
    }
}