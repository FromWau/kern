package com.fromwau.kern.exec

/** The points in a child's life where a test probe is called, to throw there as a bug in kern would. */
internal enum class ChildStep {
    ThreadStart,
    Spawn,
    Started,
    Read,
    WriteStdin,
    Wait,
    Reaped,
    Stop,
    Wake,
}
