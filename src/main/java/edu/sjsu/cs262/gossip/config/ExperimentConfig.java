package edu.sjsu.cs262.gossip.config;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.*;

/**
 * Stores all configuration parameters required to execute one gossip
 * network experiment.
 * <p>
 * This class acts as the central configuration source for the experiment.
 * Other components read their settings from this object instead of
 * defining their own configuration values.
 * <p>
 * The configuration includes:
 * - Initial number of nodes.
 * - Network dimensions and communication radius.
 * - Random seed for reproducibility.
 * - Gossip algorithm to execute.
 * - Initial temperature field.
 * - Node churn rate and message loss probability.
 * - Timing parameters for node ticks, experiment duration, and monitoring.
 * <p>
 * Using a master seed allows experiments to be reproduced with the
 * same initial random conditions.
 *
 * @param n number of nodes initially created in the network
 * @param L side length of the square simulation area
 * @param R communication radius; two nodes are neighbors if their
 *          Euclidean distance is less than or equal to R
 * @param seed master random seed used for node positions,
 *             initial readings, and per-node randomness
 * @param algorithm gossip algorithm used by the experiment
 * @param field shape of the initial temperature readings
 * @param churnRate network-wide churn events per second;
 *                  each event is either a crash or a join
 * @param lossProbability probability that an individual message is dropped
 * @param meanTick average time between a node's clock ticks
 * @param duration total duration of the experiment
 * @param sampleInterval time interval between Monitor measurements
 */
public record ExperimentConfig(

        // Number of nodes initially participating in the network.
        // For example, n = 100 creates 100 initial gossip nodes.
        int n,

        // Length of one side of the square simulation area.
        // Nodes are placed within coordinates [0, L) for both X and Y.
        double L,

        // Maximum distance between two nodes for them to be considered
        // neighbors in the random geometric network.
        double R,

        // Master random seed used to initialize random number generators.
        // Using the same seed helps make experiment runs reproducible.
        long seed,

        // Determines which gossip algorithm implementation will run.
        Algorithm algorithm,

        // Determines how initial temperature readings are distributed
        // across the simulation area.
        Field field,

        // Expected number of churn events per second across the entire
        // network. A churn event represents either a node crash or join.
        // A value of 0 disables churn.
        double churnRate,

        // Probability that any individual message sent between nodes
        // is dropped during communication.
        // For example, 0.1 means a 10% message loss probability.
        double lossProbability,

        // Average time between consecutive clock ticks of a node.
        Duration meanTick,

        // Total amount of time the experiment is allowed to run.
        Duration duration,

        // How frequently the Monitor records experiment measurements.
        Duration sampleInterval) {

    /**
     * Defines the available gossip algorithm implementations.
     * <p>
     * Each algorithm represents a different strategy for exchanging
     * information and estimating the network-wide average.
     */
    public enum Algorithm {

        // Nodes exchange information using pairwise communication.
        PAIRWISE,

        // Uses the push-sum algorithm to estimate the network average
        // through the exchange of sum and weight values.
        PUSH_SUM,

        // Push-sum variant with additional termination behavior.
        // The take-back algorithm occurs when the sender thinks
        // the receiving node has crashed.
        // The message's sum and weight are restored,
        // recovering the lost mass.
        PUSH_SUM_TB,

        // Uses momentum to influence the update process and potentially
        // improve convergence behavior.
        MOMENTUM,

        // Combines multiple gossip algorithm strategies.
        HYBRID,

        PAIRWISE_TB,

        MOMENTUM_TB
    }

    /**
     * Defines the possible distributions of initial temperature readings.
     * <p>
     * The selected field determines how temperature values are assigned
     * to nodes when the network is initially created.
     */
    public enum Field {

        // Independent and identically distributed random readings.
        // Each node receives an independently generated value.
        IID,

        // A smooth temperature gradient from left to right.
        // Temperature values vary gradually with position.
        SMOOTH,

        // Divides the simulation area into two regions:
        // one hot region and one cold region.
        HALF
    }

    // Defines all accepted command-line configuration keys.
    // Any argument that is not included in this set is rejected.
    //
    // Example:
    // n=200 algorithm=PUSH_SUM churn=0.5
    private static final Set<String> KEYS = Set.of(
            "n", "L", "R", "seed", "algorithm", "field", "churn", "loss", "tickMs", "durationSec", "sampleMs",
            "beta", "hybridThreshold", "timeoutTicks", "config");

    /**
     * Compact constructor used to validate configuration values
     * whenever a new ExperimentConfig record is created.
     * <p>
     * Prevents invalid parameters from being used during an experiment.
     *
     * @throws IllegalArgumentException if any configuration parameter
     *                                  violates its required constraints
     */
    public ExperimentConfig {

        // The experiment must start with at least two nodes.
        if (n < 2)
            throw new IllegalArgumentException("n must be >= 2");

        // The simulation area and communication radius must be positive.
        if (L <= 0 || R <= 0)
            throw new IllegalArgumentException("L and R must be > 0");

        // Churn rate cannot be negative.
        // A value of zero means that churn is disabled.
        if (churnRate < 0)
            throw new IllegalArgumentException("churn must be >= 0");

        // Message loss probability must be between 0 (inclusive)
        // and 1 (exclusive).
        //
        // 0.0 = no messages are dropped.
        // 0.5 = approximately 50% of messages are dropped.
        // Values of 1.0 or higher are not allowed.
        if (lossProbability < 0 || lossProbability >= 1)
            throw new IllegalArgumentException("loss must be in [0, 1)");

        // Validate experiment timing parameters.
        //
        // meanTick must be positive.
        // duration cannot be negative.
        // sampleInterval must be positive.
        //
        // A zero duration is allowed, although it would result in
        // an experiment with no running time.
        if (meanTick.isZero() || meanTick.isNegative()
                || duration.isNegative()
                || sampleInterval.isZero()
                || sampleInterval.isNegative())
            throw new IllegalArgumentException(
                    "durations must be positive");
    }

    /**
     * Calculates an approximate communication radius at which a
     * random geometric graph becomes connected with high probability
     * asymptotically.
     * <p>
     * The calculation is based on the theoretical connectivity
     * threshold for randomly distributed nodes in a square area.
     * <p>
     * Formula:
     * <p>
     * R = L * sqrt(ln(n) / (PI * n))
     * <p>
     * Where:
     * n = number of nodes
     * L = side length of the square simulation area
     * PI = mathematical constant pi
     * <p>
     * This provides a theoretical starting point for choosing
     * the communication radius when constructing the network.
     *
     * @param n number of nodes in the network
     * @param L side length of the square simulation area
     * @return approximate communication radius for connectivity
     */
    public static double connectivityRadius(int n, double L) {

        // Calculate and return the theoretical connectivity radius.
        return L * Math.sqrt(Math.log(n) / (Math.PI * n));
    }

    /**
     * Settings, lowest priority first: built-in defaults, then experiment.properties (from the classpath, or the file
     * named by config=path), then key=value command-line arguments.
     */
    public static ExperimentConfig load(String... args) throws IOException {
        var kv = new HashMap<String, String>();
        String file = null;
        for (var a : args) if (a.startsWith("config=")) file = a.substring("config=".length());

        var props = new Properties();
        if (file != null) {
            try (var in = Files.newBufferedReader(Path.of(file))) { props.load(in); }
        } else {
            try (var in = ExperimentConfig.class.getResourceAsStream("/experiment.properties")) {
                if (in != null) props.load(in);                 // no file is fine: defaults apply
            }
        }
        for (var key : props.stringPropertyNames()) put(kv, key, props.getProperty(key), "the properties file");
        for (var a : args) {
            if (a.startsWith("config=")) continue;
            var p = a.split("=", 2);
            if (p.length != 2) throw new IllegalArgumentException("Expected key=value, got '" + a + "'");
            put(kv, p[0], p[1], "the arguments");
        }
        return fromMap(kv);
    }

    /**
     * Creates an ExperimentConfig from command-line arguments.
     * <p>
     * Arguments must use the key=value format.
     * <p>
     * Example:
     * <p>
     * n=200 algorithm=PUSH_SUM churn=0.5 durationSec=30
     * <p>
     * Any omitted argument receives its default value.
     * <p>
     * The method first parses the arguments into a HashMap,
     * then converts the values into the appropriate Java types,
     * and finally creates an ExperimentConfig instance.
     *
     * @param args command-line arguments in key=value format
     * @return a validated ExperimentConfig instance
     *
     * @throws IllegalArgumentException if an unknown key is provided
     * @throws NumberFormatException if a numeric argument is invalid
     * @throws IllegalArgumentException if an algorithm or field name
     *                                  does not match an enum value
     */
    public static ExperimentConfig fromArgs(String... args) {
        var kv = new HashMap<String, String>();
        for (var a : args) {
            var p = a.split("=", 2);
            if (p.length != 2) throw new IllegalArgumentException("Expected key=value, got '" + a + "'");
            put(kv, p[0], p[1], "the arguments");
        }
        return fromMap(kv);
    }

    private static void put(Map<String, String> kv, String key, String value, String source) {
        if (!KEYS.contains(key)) {
            throw new IllegalArgumentException("Unknown setting '" + key + "' in " + source
                    + ". Valid settings: " + new TreeSet<>(KEYS));       // catches typos such as tickMS
        }
        value = value.trim();
        if (!value.isEmpty()) kv.put(key, value);                        // an empty value means "use the default"
    }

    /**
     * Helper function for parsing command-line arguments.
     *
     * @param args command-line arguments in key=value format
     * @return a HashMap that stores parsed arguments
     */
    private static HashMap<String, String> fromArgsHelper(String[] args) {
        HashMap<String, String> kv = new HashMap<>();

        // Process each command-line argument.
        for (String a : args) {

            // Split the argument into key and value using the first '='.
            // The limit of 2 ensures that additional '=' characters
            // remain part of the value.
            String[] p = a.split("=", 2);

            // Validate the argument format and check whether its key
            // is included in the list of supported configuration keys.
            if (p.length != 2 || !KEYS.contains(p[0]))

                throw new IllegalArgumentException(
                        "Unknown argument '" + a + "'. Keys: " + KEYS);

            // Store the parsed key-value pair.
            // If the same key appears more than once, the latest value
            // replaces the previous value.
            kv.put(p[0], p[1]);

        }

        return kv;
    }

    private static ExperimentConfig fromMap(Map<String, String> kv) {
        int n = Integer.parseInt(kv.getOrDefault("n", "1000"));
        double L = Double.parseDouble(kv.getOrDefault("L", "500"));
        double R = kv.containsKey("R") ? Double.parseDouble(kv.get("R")) : 1.5 * connectivityRadius(n, L);
        var cfg = new ExperimentConfig(
                n, L, R,
                Long.parseLong(kv.getOrDefault("seed", "42")),
                Algorithm.valueOf(kv.getOrDefault("algorithm", "PUSH_SUM").toUpperCase()),
                Field.valueOf(kv.getOrDefault("field", "IID").toUpperCase()),
                Double.parseDouble(kv.getOrDefault("churn", "0")),
                Double.parseDouble(kv.getOrDefault("loss", "0")),
                Duration.ofMillis(Long.parseLong(kv.getOrDefault("tickMs", "50"))),
                Duration.ofSeconds(Long.parseLong(kv.getOrDefault("durationSec", "60"))),
                Duration.ofMillis(Long.parseLong(kv.getOrDefault("sampleMs", "100"))));

        // Algorithm parameters are read by the node classes through system properties (one configuration per JVM).
        // A -D option on the command line wins over the file.
        double beta = Double.parseDouble(kv.getOrDefault("beta", "0.3"));
        double threshold = Double.parseDouble(kv.getOrDefault("hybridThreshold", "0.02"));
        int timeout = Integer.parseInt(kv.getOrDefault("timeoutTicks", "10"));
        if (beta < 0 || beta >= 1) throw new IllegalArgumentException("beta must be in [0, 1)");
        if (threshold < 0) throw new IllegalArgumentException("hybridThreshold must be >= 0");
        if (timeout < 1) throw new IllegalArgumentException("timeoutTicks must be >= 1");
        setDefaultProperty("momentum.beta", String.valueOf(beta));
        setDefaultProperty("hybrid.threshold", String.valueOf(threshold));
        setDefaultProperty("gossip.timeoutTicks", String.valueOf(timeout));
        return cfg;
    }

    private static void setDefaultProperty(String name, String value) {
        if (System.getProperty(name) == null) System.setProperty(name, value);
    }
}
