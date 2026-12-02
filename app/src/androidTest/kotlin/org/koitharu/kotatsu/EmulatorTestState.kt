package org.koitharu.kotatsu

import android.app.KeyguardManager
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertFalse
import org.junit.rules.TestRule
import org.junit.runner.Description
import org.junit.runners.model.Statement

internal object EmulatorTestState {
	val rule: TestRule = object : TestRule {
		override fun apply(base: Statement, description: Description): Statement = object : Statement() {
			override fun evaluate() {
				wakeAndDismissUnsecuredKeyguard()
				try {
					base.evaluate()
				} finally {
					wakeAndDismissUnsecuredKeyguard()
				}
			}
		}
	}

	fun wakeAndDismissUnsecuredKeyguard() {
		val instrumentation = InstrumentationRegistry.getInstrumentation()
		val context = instrumentation.targetContext
		val keyguard = checkNotNull(context.getSystemService(KeyguardManager::class.java))
		assertFalse("Test emulator must not retain a screen credential", keyguard.isDeviceSecure)
		fun shell(command: String) {
			instrumentation.uiAutomation.executeShellCommand(command).use {
				ParcelFileDescriptor.AutoCloseInputStream(it).bufferedReader().readText()
			}
		}
		for (attempt in 0 until 3) {
			shell("input keyevent 224")
			shell("wm dismiss-keyguard")
			shell("input keyevent 82")
			shell("input swipe 540 1800 540 200 250")
			SystemClock.sleep(250L)
			if (!keyguard.isKeyguardLocked) break
		}
		shell("cmd statusbar collapse")
		assertFalse("Unsecured keyguard must be dismissed before each test", keyguard.isKeyguardLocked)
	}
}
