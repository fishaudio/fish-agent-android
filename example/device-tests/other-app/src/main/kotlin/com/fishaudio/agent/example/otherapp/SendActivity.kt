package com.fishaudio.agent.example.otherapp

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Intent
import android.os.Bundle
import android.util.Log

/**
 * Any other app on the phone. It sends the example app a scripted command
 * the two ways an app could try, with the extras it was started with, and
 * logs what Android made of each:
 *
 *     adb shell am start -n com.fishaudio.agent.example.otherapp/.SendActivity --es cmd start
 *     adb logcat -s FishOtherApp
 */
class SendActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val extras = intent.extras ?: Bundle()
        // Where adb sends commands. An app is not let in.
        val command = start(".CommandActivity", extras)
        // The launcher screen, which any app can start. It reads no command from the Intent.
        val main = start(".MainActivity", extras)
        Log.i("FishOtherApp", "sent command-activity=$command main-activity=$main")
        finish()
    }

    private fun start(activity: String, extras: Bundle): String = try {
        startActivity(Intent().setClassName(EXAMPLE, EXAMPLE + activity).putExtras(extras).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        "started"
    } catch (error: SecurityException) {
        "refused"
    } catch (error: ActivityNotFoundException) {
        "not-found"
    }

    private companion object {
        const val EXAMPLE = "com.fishaudio.agent.example"
    }
}
