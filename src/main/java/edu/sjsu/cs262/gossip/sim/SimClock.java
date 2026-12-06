package edu.sjsu.cs262.gossip.sim;

import java.util.random.RandomGenerator;

/**
 * Represents the simulation clock used by gossip nodes.
 * <p>
 * Instead of every node updating at the same time, each node
 * receives its own independently generated clock ticks.
 * <p>
 * The time between consecutive ticks follows an exponential
 * probability distribution.
 * <p>
 * This models asynchronous communication and computation,
 * as used in Boyd's asynchronous gossip model.
 *
 * @param meanTickNanos average time between consecutive ticks,
 *                      measured in nanoseconds
 */
public record SimClock(long meanTickNanos) {

    /**
     * Generates the time delay until the next clock tick.
     * <p>
     * The delay follows an exponential distribution:
     * <p>
     *     delay = -ln(1 - U) * meanTickNanos
     * <p>
     * Where:
     *     U = uniformly distributed random number between 0 and 1
     * <p>
     * The exponential distribution means that:
     * - Short delays are relatively common.
     * - Longer delays are possible but less likely.
     * - The time until the next tick is independent of previous ticks.
     * <p>
     * This allows different nodes to operate asynchronously,
     * rather than requiring a synchronized global clock.
     *
     * @param rng random number generator used to produce
     *            the uniformly distributed random value
     *
     * @return randomly generated delay in nanoseconds
     */
    public long nextDelayNanos(RandomGenerator rng) {

        // Generate a uniformly distributed random number U.
        //
        // rng.nextDouble() produces a value in [0, 1).
        double randomValue = rng.nextDouble();

        // Apply the inverse cumulative distribution function
        // of the exponential distribution.
        //
        // -Math.log(1.0 - randomValue) generates an
        // exponentially distributed random value with
        // a mean of approximately 1.
        //
        // Multiplying by meanTickNanos scales the result
        // to the desired average time between ticks.
        double delay = -Math.log(1.0 - randomValue)
                * this.meanTickNanos;

        // Convert the calculated delay into a long integer
        // representing nanoseconds.
        return (long) delay;
    }
}
