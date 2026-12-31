package com.viewer360.app

import android.content.Context
import android.content.pm.PackageManager
import android.util.Log
import com.hzbhd.midware.jni.BodaGpio
import java.lang.reflect.InvocationTargetException

/** The head unit's input lines. All of them are active low. */
interface InputLines {
    fun input(index: Int): Int
    fun reverse(): Int

    companion object {
        /** Null if the library is missing or Android keeps it from us. */
        fun open(context: Context): InputLines? = direct() ?: throughOriginal(context)

        private fun direct(): InputLines? = usable(
            object : InputLines {
                override fun input(index: Int) = BodaGpio.getInput(index)
                override fun reverse() = BodaGpio.getReverse()
            },
        )

        /**
         * Android gives firmware libraries only to apps that came with the firmware. The original app may be one,
         * and since it shares our user id, its class loader can be used here. Only while it is turned off: Android
         * ends every process that uses an app's code when that app changes, and as long as it runs it broadcasts
         * the signals itself.
         */
        private fun throughOriginal(context: Context): InputLines? {
            if (OriginalApp.state(context) != OriginalApp.State.OFF) return null
            return try {
                val loader = context.createPackageContext(OriginalApp.PACKAGE, Context.CONTEXT_INCLUDE_CODE).classLoader
                val type = loader.loadClass(BodaGpio::class.java.name)
                val getInput = type.getMethod("getInput", Int::class.javaPrimitiveType)
                val getReverse = type.getMethod("getReverse")
                usable(
                    object : InputLines {
                        override fun input(index: Int) = getInput.invoke(null, index) as Int
                        override fun reverse() = getReverse.invoke(null) as Int
                    },
                )
            } catch (e: PackageManager.NameNotFoundException) {
                null
            } catch (e: ReflectiveOperationException) {
                Log.i(TAG, "The original app has no input lines either", e)
                null
            } catch (e: SecurityException) {
                Log.i(TAG, "The original app's code is not accessible", e)
                null
            }
        }

        private fun usable(lines: InputLines): InputLines? = try {
            lines.input(BodaGpio.TURN_LEFT)
            lines
        } catch (e: LinkageError) {
            Log.i(TAG, "Input lines not available: ${e.message}")
            null
        } catch (e: InvocationTargetException) {
            Log.i(TAG, "Input lines not available: ${e.cause}")
            null
        }
    }
}
