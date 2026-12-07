package com.agate.gamebooster.mapping

interface TouchInjector {
    val maxSlots: Int

    fun prepare(): Boolean

    fun dispatchDown(pointerId: Int, screenX: Float, screenY: Float)

    fun dispatchMove(pointerId: Int, screenX: Float, screenY: Float)

    fun dispatchUp(pointerId: Int)

    fun dispatchSimultaneousDown(pointers: List<Pair<Int, Pair<Float, Float>>>) {
        for ((pointerId, point) in pointers) {
            dispatchDown(pointerId, point.first, point.second)
        }
    }

    fun dispatchSimultaneousUp(pointerIds: List<Int>) {
        for (pointerId in pointerIds) {
            dispatchUp(pointerId)
        }
    }

    fun releaseAll()

    fun shutdown()

    fun currentError(): String? = null
}
