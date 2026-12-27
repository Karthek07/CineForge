package com.cineforge.app.engine

/** Counts drawn frames, so an export that went silent can be told from one that is just slow. */
object Pulse { val count = java.util.concurrent.atomic.AtomicLong() }
