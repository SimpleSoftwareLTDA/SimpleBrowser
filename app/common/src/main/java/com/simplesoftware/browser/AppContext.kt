package com.simplesoftware.browser

import android.app.Application
import android.content.Context
import android.content.pm.ApplicationInfo

class AppContext {
    companion object {
        private var instance: Application? = null
        private var config: Config? = null

        fun init(app: Application, config: Config) {
            this.instance = app
            this.config = config
        }

        fun get(): Context {
            return instance ?: throw IllegalStateException("AppContext is not initialized")
        }

        fun provideConfig(): Config {
            return config ?: throw IllegalStateException("AppContext is not initialized")
        }

        fun isDebugBuild(): Boolean {
            val app = instance ?: return false
            return (app.applicationInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        }
    }
}