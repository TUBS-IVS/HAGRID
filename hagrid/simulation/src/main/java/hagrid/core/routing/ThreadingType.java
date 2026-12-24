package hagrid.core.routing;

/** Initial carrier routing uses a fixed worker pool. Legacy names remain valid for callers. */
public enum ThreadingType {
    @Deprecated FORK_JOIN_POOL,
    @Deprecated MAT_SIM_THREAD_POOL,
    @Deprecated COMPLETABLE_FUTURE,
    /** Limit the same pool to one worker. */
    SINGLE_THREAD,
    @Deprecated REACTOR,
    FIXED_THREAD_POOL
}
