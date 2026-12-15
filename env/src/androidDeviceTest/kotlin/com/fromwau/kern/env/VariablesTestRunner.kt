package com.fromwau.kern.env

import android.os.Bundle
import android.system.Os
import androidx.test.runner.AndroidJUnitRunner

/** Sets what the build sets for every other test task, since an instrumented process inherits only zygote's. */
class VariablesTestRunner : AndroidJUnitRunner() {
    override fun onCreate(arguments: Bundle) {
        Os.setenv("KERN_ENV_PROBE", "kern env probe", true)
        Os.setenv("KERN_ENV_EQ", "B=c", true)
        super.onCreate(arguments)
    }
}
