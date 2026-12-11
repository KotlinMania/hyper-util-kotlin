package io.github.kotlinmania.hyperutil.testutils

import io.github.kotlinmania.tokio.runtime.Builder
import io.github.kotlinmania.tokio.runtime.Runtime

public fun runtime(): Runtime =
    Builder
        .newCurrentThread()
        .enableAll()
        .build()
        .expect("new rt")
