package com.uvm.autoclicker

import android.annotation.SuppressLint
import android.graphics.Region
import android.os.Build
import android.view.View
import android.view.ViewTreeObserver
import java.lang.reflect.InvocationHandler
import java.lang.reflect.Proxy

/**
 * 창 하나에서 정한 모양만 터치를 받고 나머지는 아래 앱으로 통과시킨다.
 * 원이나 감지층을 조각마다 창으로 만들면 포인트 40개에서 창이 200개를 넘어 앱이 몇 초씩 굳는다.
 * 안드로이드 13부터는 공개 기능, 11까지는 내부 기능을 쓴다. 12는 둘 다 막혀 있어 supported 가 false 다.
 */
@SuppressLint("PrivateApi", "DiscouragedPrivateApi", "SoonBlockedPrivateApi", "BlockedPrivateApi")
object TouchRegion {
    private class Hidden {
        private val info = Class.forName("android.view.ViewTreeObserver\$InternalInsetsInfo")
        private val listener = Class.forName("android.view.ViewTreeObserver\$OnComputeInternalInsetsListener")
        private val add = ViewTreeObserver::class.java.getMethod("addOnComputeInternalInsetsListener", listener)
        private val setMode = info.getMethod("setTouchableInsets", Int::class.javaPrimitiveType)
        private val area = info.getField("touchableRegion")
        private val mode = info.getField("TOUCHABLE_INSETS_REGION").getInt(null)

        init {
            // 시스템이 부를 함수가 실제로 만들어졌는지 확인한다. 없으면 화면을 그리다 앱이 죽는다
            check(proxy { Region() }.javaClass.declaredMethods.any { it.name == "onComputeInternalInsets" })
        }

        private fun proxy(region: () -> Region): Any =
            Proxy.newProxyInstance(TouchRegion::class.java.classLoader, arrayOf(listener), InvocationHandler { self, m, args ->
                when (m.name) {
                    "onComputeInternalInsets" -> {
                        try {
                            setMode.invoke(args[0], mode)
                            (area.get(args[0]) as Region).set(region())
                        } catch (_: Throwable) {}
                        null
                    }
                    "equals" -> self === args?.getOrNull(0)
                    "hashCode" -> System.identityHashCode(self)
                    "toString" -> "TouchRegion"
                    else -> null
                }
            })

        fun install(view: View, region: () -> Region) { add.invoke(view.viewTreeObserver, proxy(region)) }
    }

    private val hidden: Hidden? by lazy { if (Build.VERSION.SDK_INT > 30) null else try { Hidden() } catch (_: Throwable) { null } }

    val supported: Boolean get() = Build.VERSION.SDK_INT >= 33 || hidden != null

    /** 창에 붙이기 전에 부른다. region 은 창 안 좌표이고, 모양이 바뀌면 refresh 를 부른다. */
    fun install(view: View, region: () -> Region) {
        view.setTag(R.id.touch_region, region)
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (Build.VERSION.SDK_INT >= 33) refresh(v)
                else try { hidden?.install(v, region) } catch (_: Throwable) {}
            }
            override fun onViewDetachedFromWindow(v: View) {}
        })
    }

    @Suppress("UNCHECKED_CAST")
    fun refresh(view: View) {
        if (Build.VERSION.SDK_INT >= 33) {
            val region = view.getTag(R.id.touch_region) as? () -> Region ?: return
            view.rootSurfaceControl?.setTouchableRegion(region())
        } else view.requestLayout()
    }
}
