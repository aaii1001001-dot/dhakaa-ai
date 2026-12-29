package com.astry.code

import android.app.Application
import com.astry.code.data.Db
import com.astry.code.data.Settings
import com.astry.code.files.SafFs
import okhttp3.OkHttpClient

class App : Application() {
    // Lazy so that a cold start opens neither the database nor the network stack before the first frame.
    val db by lazy { Db(this) }
    val settings by lazy { Settings(this) }
    val http by lazy { OkHttpClient() }
    val fs by lazy { SafFs(contentResolver, { settings.roots }, { settings.roots = it }) }
}
