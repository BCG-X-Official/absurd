package dev.earendilworks.absurd;

/**
 * Hooks that customize client behavior.  Each field is optional.
 */
public final class Hooks {

    /**
     * Invoked before a task is enqueued; may inspect or mutate the spawn
     * options.  Throwing aborts the spawn.
     */
    @FunctionalInterface
    public interface BeforeSpawn {
        SpawnOptions apply(String taskName, Object params, SpawnOptions options);
    }

    /**
     * Wraps task execution.  Call {@code execute.get()} to run the handler and
     * return its result (or rethrow its failure).  Useful for tracing, metrics,
     * or injecting cancellation tokens.
     */
    @FunctionalInterface
    public interface WrapTaskExecution {
        Object apply(TaskContext ctx, java.util.function.Supplier<Object> execute) throws Throwable;
    }

    private BeforeSpawn beforeSpawn;
    private WrapTaskExecution wrapTaskExecution;

    public BeforeSpawn beforeSpawn() { return beforeSpawn; }
    public WrapTaskExecution wrapTaskExecution() { return wrapTaskExecution; }

    public Hooks beforeSpawn(BeforeSpawn v) { this.beforeSpawn = v; return this; }
    public Hooks wrapTaskExecution(WrapTaskExecution v) { this.wrapTaskExecution = v; return this; }

    public static Hooks builder() {
        return new Hooks();
    }

    /** Terminal operation returning this builder; for the {@code .builder()...build()} idiom. */
    public Hooks build() { return this; }
}
