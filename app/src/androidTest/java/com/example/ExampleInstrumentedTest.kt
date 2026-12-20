package com.example

import android.content.Context
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class ExampleInstrumentedTest {
  @Test
  fun applicationContextMatchesInstalledPackage() {
    val appContext = InstrumentationRegistry.getInstrumentation().targetContext
    assertEquals(BuildConfig.APPLICATION_ID, appContext.packageName)
  }

  @Test
  fun mainActivityLaunchesAndCreatesContentView() {
    val appContext = InstrumentationRegistry.getInstrumentation().targetContext
    appContext.getSharedPreferences("skillect_notification_permissions", Context.MODE_PRIVATE)
      .edit()
      .putBoolean("notification_access_prompt_completed", true)
      .commit()

    ActivityScenario.launch(MainActivity::class.java).use { scenario ->
      scenario.onActivity { activity ->
        assertFalse(activity.isFinishing)
        assertNotNull(activity.findViewById(android.R.id.content))
      }
    }
  }
}