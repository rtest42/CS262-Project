package edu.sjsu.cs262.gossip.data;

import edu.sjsu.cs262.gossip.config.ExperimentConfig;
import edu.sjsu.cs262.gossip.topology.GraphBuilder.Graph;

import java.util.Arrays;
import java.util.SplittableRandom;
import java.util.random.RandomGenerator;

/**
 * Generates initial temperature readings for nodes in the gossip network.
 * <p>
 * This class is responsible for assigning temperature values to nodes
 * based on their positions and the temperature field selected in the
 * experiment configuration.
 * <p>
 * It also calculates the true average and standard deviation of the
 * initial temperature readings.
 * <p>
 * These statistical values are used as reference values when evaluating
 * how accurately the gossip algorithms estimate the network-wide average.
 * <p>
 * The class supports three temperature distributions:
 * <p>
 * - IID: Independent random temperature readings for each node.
 * - SMOOTH: A gradual temperature gradient from left to right.
 * - HALF: A hot left half and a cold right half.
 * <p>
 * The class also provides a {@code reading()} method for generating an initial
 * temperature value for an individual node, including nodes that join
 * the network during churn.
 */
public final class TemperatureField {

    /**
     * Stores the initial temperature readings and their statistical values.
     * <p>
     * This record contains the temperature assigned to each node,
     * the true average temperature, and the standard deviation.
     *
     * @param values array containing the initial temperature reading
     *               for each node, where values[i] belongs to node i
     * @param mean true arithmetic average of all initial readings
     * @param standardDeviation standard deviation of the initial readings,
     *                          measuring how spread out the temperatures are
     */
    public record Readings(
            double[] values,
            double mean,
            double standardDeviation) {
    }

    // Standard deviation of the random noise added to SMOOTH and HALF
    // temperature distributions.
    //
    // A smaller value produces less variation around the underlying
    // temperature pattern.
    private static final double NOISE_SD = 0.5;

    /**
     * Private constructor prevents objects of this class from being created.
     * <p>
     * TemperatureField only provides static methods, so an instance
     * of the class is unnecessary.
     */
    private TemperatureField() {
    }

    /**
     * Generates initial temperature readings for every node in the graph.
     * <p>
     * Each node receives a temperature based on:
     * - Its horizontal position in the simulation area.
     * - The temperature distribution selected in ExperimentConfig.
     * - A random noise value when applicable.
     * <p>
     * After generating all readings, the method calculates:
     * - The true arithmetic mean.
     * - The population standard deviation.
     * <p>
     * These values provide a baseline for measuring the accuracy
     * of the gossip algorithms during the experiment.
     *
     * @param g graph containing the initial network nodes and their positions
     * @param cfg experiment configuration containing the random seed
     *            and selected temperature field
     * @return Readings object containing all initial temperatures,
     *         their true average, and standard deviation
     */
    public static Readings generate(Graph g, ExperimentConfig cfg) {

        // Create a random number generator using the experiment seed.
        // XOR with a constant creates a separate random stream from
        // other random generators used in the experiment.
        // This helps maintain reproducibility.
        SplittableRandom rng = new SplittableRandom(
                cfg.seed() ^ 0x9E3779B97F4A7C15L);

        // Create an array to store the temperature reading of each node.
        // The array length matches the number of nodes in the graph.
        double[] v = new double[g.size()];

        // Generate one temperature reading for every node.
        for (int i = 0; i < v.length; i++)

            // Use the node's horizontal coordinate to determine
            // its temperature according to the selected field.
            v[i] = reading(cfg, g.x()[i], rng);

        // Calculate the arithmetic mean of all initial temperature readings.
        // Mean = (v[0] + v[1] + ... + v[n-1]) / n
        // orElseThrow() throws an exception if the array is empty.
        double mean = Arrays.stream(v)
                .average()
                .orElseThrow();

        // Calculate the population variance.
        // Variance = sum((reading - mean)^2) / n
        double variance = Arrays.stream(v)
                .map(x -> (x - mean) * (x - mean))
                .average()
                .orElseThrow();

        // Calculate the population standard deviation.
        // It measures how much the initial temperature readings
        // typically differ from their average.
        double standardDeviation = Math.sqrt(variance);

        // Return all initial readings and their statistical values.
        return new Readings(v, mean, standardDeviation);
    }

    /**
     * Generates a single temperature reading for a node based on
     * its horizontal position and the configured temperature field.
     * <p>
     * This method is used both when initially creating the network
     * and when new nodes join during churn.
     * <p>
     * The selected field determines how the temperature is calculated:
     * <p>
     * IID:
     *   Each node receives an independent random reading.
     * <p>
     * SMOOTH:
     *   Temperature gradually increases from left to right.
     *   Small random noise is added to the gradient.
     * <p>
     * HALF:
     *   Nodes on the left half receive higher temperatures.
     *   Nodes on the right half receive lower temperatures.
     *   Small random noise is added to both regions.
     *
     * @param cfg experiment configuration containing the selected field
     *            and simulation area dimensions
     * @param x horizontal position of the node
     * @param rng random number generator used to generate Gaussian noise
     * @return generated temperature reading for the node
     */
    public static double reading(
            ExperimentConfig cfg,
            double x,
            RandomGenerator rng) {

        // Get the side length of the square simulation area.
        // This is used to normalize the node's horizontal position.
        double L = cfg.L();

        // Select the temperature generation strategy based on
        // the field configured for the experiment.
        return switch (cfg.field()) {

            // IID: Independent and identically distributed readings.
            //
            // Each node receives a random temperature generated
            // from a Gaussian (normal) distribution.
            //
            // Mean = 20
            // Standard deviation = 5
            //
            // nextGaussian() generates a normally distributed
            // random value with mean 0 and standard deviation 1.
            // Multiplying by 5 gives a standard deviation of 5.
            case IID -> 20 + 5 * rng.nextGaussian();

            // SMOOTH: Creates a gradual temperature gradient
            // from left to right across the simulation area.
            //
            // The base temperature increases linearly:
            //
            // x = 0  -> approximately 10 degrees
            // x = L  -> approximately 40 degrees
            //
            // A small Gaussian noise value is added to introduce
            // variation between nodes at similar positions.
            //
            // NOISE_SD = 0.5
            case SMOOTH ->
                    10 + 30 * x / L
                            + NOISE_SD * rng.nextGaussian();

            // HALF: Divides the simulation area into two regions.
            //
            // Left half (x < L/2):
            // Base temperature = 30.
            //
            // Right half (x >= L/2):
            // Base temperature = 10.
            //
            // Gaussian noise is added to both regions so that
            // readings are not exactly identical within each half.
            case HALF ->
                    (x < L / 2 ? 30 : 10)
                            + NOISE_SD * rng.nextGaussian();
        };
    }
}
