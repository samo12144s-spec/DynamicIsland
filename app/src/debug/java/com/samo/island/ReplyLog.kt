package com.samo.island

import android.app.RemoteInput
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log

/** Debug only: receives the demo message's quick reply and logs what was typed. */
class ReplyLog : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        Log.i("IslandReply", "reply=" + RemoteInput.getResultsFromIntent(i)?.getCharSequence("text"))
    }
}
