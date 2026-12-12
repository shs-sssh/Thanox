package com.shellsin.applistvisibility.hook

import android.util.Log
import github.tornaco.android.thanos.services.xposed.ThanoxHookParam
import github.tornaco.android.thanos.services.xposed.XposedAdapter
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import java.lang.reflect.Executable
import java.lang.reflect.Member
import java.util.function.Consumer

/**
 * LibXposed API 102 bridge for the original public Thanox patchx-lib runtime.
 *
 * The original Thanox callback contract is retained; old before/after callbacks
 * are translated to LibXposed's interceptor-chain model.
 */
internal class LibXposed102Adapter(
    private val module: XposedModule
) : XposedAdapter {

    override fun log(message: String) {
        module.log(Log.INFO, TAG, message)
    }

    override fun log(message: String, throwable: Throwable) {
        module.log(Log.ERROR, TAG, "$message\n${Log.getStackTraceString(throwable)}")
    }

    override fun hookBefore(
        member: Member,
        exceptionMode: XposedAdapter.ExceptionModeCompat,
        callback: Consumer<ThanoxHookParam>
    ) {
        install(member, exceptionMode, callback, before = true)
    }

    override fun hookAfter(
        member: Member,
        exceptionMode: XposedAdapter.ExceptionModeCompat,
        callback: Consumer<ThanoxHookParam>
    ) {
        install(member, exceptionMode, callback, before = false)
    }

    private fun install(
        member: Member,
        exceptionMode: XposedAdapter.ExceptionModeCompat,
        callback: Consumer<ThanoxHookParam>,
        before: Boolean
    ) {
        val executable = member as? Executable
            ?: throw IllegalArgumentException("Unsupported hook member: $member")
        module.hook(executable)
            .setExceptionMode(exceptionMode.toLibXposedMode())
            .intercept { chain ->
                val args = chain.args.toTypedArray()
                val thisObject = chain.thisObject
                if (before) {
                    val param = ThanoxHookParam(member, thisObject, args, null, null, true)
                    callback.accept(param)
                    if (param.isThrowableChanged) {
                        throw param.throwable
                            ?: IllegalStateException("Thanox before-hook supplied a null throwable")
                    }
                    if (param.isSkipOriginal) param.result else chain.proceed(param.args)
                } else {
                    var result: Any? = null
                    var throwable: Throwable? = null
                    try {
                        result = chain.proceed()
                    } catch (error: Throwable) {
                        throwable = error
                    }
                    val param = ThanoxHookParam(member, thisObject, args, result, throwable, false)
                    callback.accept(param)
                    when {
                        param.isThrowableChanged -> throw param.throwable
                            ?: IllegalStateException("Thanox after-hook supplied a null throwable")
                        param.isResultChanged -> param.result
                        throwable != null -> throw throwable
                        else -> result
                    }
                }
            }
    }

    private fun XposedAdapter.ExceptionModeCompat.toLibXposedMode(): XposedInterface.ExceptionMode =
        when (this) {
            XposedAdapter.ExceptionModeCompat.DEFAULT -> XposedInterface.ExceptionMode.DEFAULT
            XposedAdapter.ExceptionModeCompat.PROTECTIVE -> XposedInterface.ExceptionMode.PROTECTIVE
            XposedAdapter.ExceptionModeCompat.PASSTHROUGH -> XposedInterface.ExceptionMode.PASSTHROUGH
        }

    private companion object {
        const val TAG = "ThanoxXposedCompat"
    }
}
