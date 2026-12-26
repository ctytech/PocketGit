package com.pocketgit.host.util

/** The innermost cause: where a failure actually happened (TLS wraps its reason twice). */
val Throwable.rootCause: Throwable get() = generateSequence(this) { it.cause }.last()

/** The most specific message a failure carries, for logs and the console. */
val Throwable.rootMessage: String
    get() {
        val root = rootCause
        return root.message?.takeIf { it.isNotBlank() } ?: root::class.java.simpleName
    }
