plugins { kotlin("multiplatform") version "2.5.0" }
kotlin { jvmToolchain(25); jvm { mainRun { mainClass = "MainKt" } } }
