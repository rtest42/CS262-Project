package edu.sjsu.cs262.gossip.demo;

import edu.sjsu.cs262.gossip.churn.ChurnController;
import edu.sjsu.cs262.gossip.config.ExperimentConfig;
import edu.sjsu.cs262.gossip.config.ExperimentConfig.Algorithm;
import edu.sjsu.cs262.gossip.config.ExperimentConfig.Field;
import edu.sjsu.cs262.gossip.data.TemperatureField;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.node.*;
import edu.sjsu.cs262.gossip.sim.SimClock;
import edu.sjsu.cs262.gossip.topology.GraphBuilder;
import edu.sjsu.cs262.gossip.topology.GraphChecks;

import javax.swing.BorderFactory;
import javax.swing.DefaultListCellRenderer;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JSpinner;
import javax.swing.JTextArea;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Component;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.GridLayout;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.time.Duration;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A visual demo of ONE small simulation at a time. Nothing is written to results/.
 * Each dot is a sensor, colored by its current estimate compared with the true average:
 * blue = too cold, white = correct, red = too hot. Gray X = crashed. Orange ring = joined during the run.
 * <p>
 * Change the settings in the panel on the right, press Reset to apply them (this builds a new network),
 * then press Start. Settings are locked while a run is going; Reset stops the run.
 * <p>
 * Run (after mvn -q compile; on Windows use backslashes in the path):
 *   java -cp target/classes edu.sjsu.cs262.gossip.demo.DemoApp
 * Optional key=value arguments only set the starting values of the controls, for example:
 *   java -cp target/classes edu.sjsu.cs262.gossip.demo.DemoApp algorithm=PUSH_SUM loss=0.1
 * The seed fixes the sensor layout and starting temperatures. Message timing, loss and churn are still random.
 */
public final class DemoApp {

    // Starting values of the controls: small and slow, so it is easy to watch.
    private static final String[] DEFAULTS = {
            "n=20", "L=100", "R=60", "seed=42", "tickMs=1000", "durationSec=15",
            "field=HALF", "algorithm=PAIRWISE", "loss=0.05", "churn=0.5"};

    private static final Color BLUE = new Color(0x3B82F6), RED = new Color(0xEF4444);
    private static final Color DARK = new Color(0x16202E), ORANGE = new Color(0xD9672A);
    private static final int DOT = 11;   // dot radius in pixels

    // ---------- one simulation (a network plus its state) ----------

    private static final class Sim {
        final ExperimentConfig cfg;
        final CopyOnWriteArrayList<GossipNode> nodes = new CopyOnWriteArrayList<>();
        final Network net;
        final NodeFactory factory;
        final double trueMean;
        final double colorScale;
        final List<double[]> history = new ArrayList<>();     // {seconds, rms error}; used on the UI thread only
        ChurnController churn;
        boolean running, finished;
        long startNanos, lastSampleNanos;

        Sim(ExperimentConfig cfg) {
            this.cfg = cfg;
            GraphBuilder.Graph g = null;
            for (int attempt = 0; attempt < 200 && g == null; attempt++) {     // new layout until the graph is connected
                var candidate = GraphBuilder.build(cfg, attempt);
                if (GraphChecks.isConnected(candidate)) g = candidate;
            }
            if (g == null) {
                throw new IllegalStateException("No connected network found. Increase the radio range or the number "
                        + "of sensors, or make the area smaller.");
            }
            var readings = TemperatureField.generate(g, cfg);
            this.trueMean = readings.mean();
            double maxDev = 1;
            for (double v : readings.values()) maxDev = Math.max(maxDev, Math.abs(v - trueMean));
            this.colorScale = maxDev;                                          // the most extreme starting reading = full color

            var network = new Network(cfg.lossProbability());
            var clock = new SimClock(cfg.meanTick().toNanos());
            this.net = network;
            this.factory = (id, x, y, v) -> switch (cfg.algorithm()) {
                case PAIRWISE -> new PairwiseNode(id, x, y, v, network, clock, cfg.seed());
                case PUSH_SUM -> new PushSumNode(id, x, y, v, network, clock, cfg.seed());
                case PUSH_SUM_TB -> new PushSumTakeBackNode(id, x, y, v, network, clock, cfg.seed());
                case MOMENTUM -> new MomentumNode(id, x, y, v, network, clock, cfg.seed());
                case HYBRID -> new HybridNode(id, x, y, v, network, clock, cfg.seed());
                case PAIRWISE_TB -> new PairwiseTakeBackNode(id, x, y, v, network, clock, cfg.seed());
                case MOMENTUM_TB -> new MomentumTakeBackNode(id, x, y, v, network, clock, cfg.seed());
            };
            for (int i = 0; i < g.size(); i++) {
                var node = factory.create(i, g.x()[i], g.y()[i], readings.values()[i]);
                node.setNeighbors(g.neighbors()[i]);
                network.register(node);
                nodes.add(node);
            }
        }

        void start() {
            if (running || finished) return;
            running = true;
            startNanos = lastSampleNanos = System.nanoTime();
            nodes.forEach(GossipNode::start);
            if (cfg.churnRate() > 0) {
                churn = new ChurnController(cfg, nodes, net, factory);
                churn.start();
            }
        }

        void stop() {
            if (!running) return;
            running = false;
            finished = true;
            if (churn != null) churn.close();
            nodes.forEach(GossipNode::stop);      // stop, not crash: sensors keep their final colors
        }

        double elapsedSec() { return (System.nanoTime() - startNanos) / 1e9; }

        /** {rms error, bias, alive count} over alive sensors, against the original true average. */
        double[] measure() {
            double sumSq = 0, sum = 0;
            int alive = 0;
            for (var n : nodes) {
                if (!n.isAlive()) continue;
                double e = n.estimate();
                sumSq += (e - trueMean) * (e - trueMean);
                sum += e;
                alive++;
            }
            if (alive == 0) return new double[]{Double.NaN, Double.NaN, 0};
            return new double[]{Math.sqrt(sumSq / alive), sum / alive - trueMean, alive};
        }
    }

    // ---------- UI state ----------

    private Sim sim;
    private JTextArea info;
    private JButton startButton, resetButton;
    private JPanel canvas, plot;
    private JComboBox<Algorithm> algoBox;
    private JComboBox<Field> fieldBox;
    private JSpinner nSpin, seedSpin, lossSpin, churnSpin, tickSpin, durSpin, sideSpin, rangeSpin;
    private final List<JComponent> controls = new ArrayList<>();

    private DemoApp(ExperimentConfig initial) {
        this.sim = new Sim(initial);
    }

    private static String friendly(Algorithm a) {
        return switch (a) {
            case PAIRWISE -> "Pairwise";
            case PUSH_SUM -> "Push-sum";
            case PUSH_SUM_TB -> "Push-sum + take-back";
            case MOMENTUM -> "Momentum";
            case HYBRID -> "Hybrid";
            case PAIRWISE_TB -> "Pairwise + take-back";
            case MOMENTUM_TB -> "Momentum + take-back";
        };
    }

    private static String friendly(Field f) {
        return switch (f) {
            case IID -> "Random (IID)";
            case SMOOTH -> "Smooth gradient";
            case HALF -> "Hot half / cold half";
        };
    }

    // ---------- actions (UI thread) ----------

    private ExperimentConfig readControls() {
        return new ExperimentConfig(
                num(nSpin).intValue(), num(sideSpin).doubleValue(), num(rangeSpin).doubleValue(),
                num(seedSpin).longValue(),
                (Algorithm) algoBox.getSelectedItem(), (Field) fieldBox.getSelectedItem(),
                num(churnSpin).doubleValue(), num(lossSpin).doubleValue() / 100.0,
                Duration.ofMillis(num(tickSpin).longValue()),
                Duration.ofSeconds(num(durSpin).longValue()),
                Duration.ofMillis(100));
    }

    private static Number num(JSpinner s) { return (Number) s.getValue(); }

    /** Builds a new network from the current control values. The old run, if any, is stopped. */
    private void reset() {
        Sim next;
        try {
            next = new Sim(readControls());
        } catch (IllegalArgumentException | IllegalStateException ex) {
            JOptionPane.showMessageDialog(null, ex.getMessage(), "Cannot build this network", JOptionPane.WARNING_MESSAGE);
            return;
        }
        sim.stop();
        sim = next;
        startButton.setText("Start");
        startButton.setEnabled(true);
        setControlsEnabled(true);
        tick();
    }

    private void startRun() {
        if (sim.running || sim.finished) return;
        sim.start();
        startButton.setEnabled(false);
        startButton.setText("Running...");
        setControlsEnabled(false);
    }

    private void setControlsEnabled(boolean on) {
        for (var c : controls) c.setEnabled(on);
    }

    private void tick() {
        var s = sim;
        double dur = s.cfg.duration().toMillis() / 1000.0;
        double t = s.running ? s.elapsedSec() : (s.finished ? dur : 0);
        double[] m = s.measure();
        if (s.running) {
            if (System.nanoTime() - s.lastSampleNanos >= 250_000_000L && !Double.isNaN(m[0])) {
                s.history.add(new double[]{t, m[0]});
                s.lastSampleNanos = System.nanoTime();
            }
            if (t >= dur) {
                s.stop();
                startButton.setText("Finished");
                setControlsEnabled(true);
            }
        }
        var st = s.net.stats();
        double tickSec = s.cfg.meanTick().toMillis() / 1000.0;
        info.setText(String.format(Locale.ROOT,
                "Algorithm:     %s%n" +
                        "True average:  %.2f C%n" +
                        "Time:          %.1f / %.0f s  (%.0f ticks)%n" +
                        "Alive sensors: %.0f of %d (+ joined)%n" +
                        "RMS error:     %.3f C%n" +
                        "Bias:          %+.3f C%n" +
                        "Messages sent: %,d   lost: %,d",
                friendly(s.cfg.algorithm()), s.trueMean, t, dur, t / tickSec,
                m[2], s.cfg.n(), m[0], m[1], st.sent(), st.lost() + st.toDead()));
        canvas.repaint();
        plot.repaint();
    }

    // ---------- drawing ----------

    private Color colorFor(double estimate) {
        double t = Math.clamp((estimate - sim.trueMean) / sim.colorScale, -1, 1);
        Color end = t < 0 ? BLUE : RED;
        double a = Math.abs(t);
        return new Color((int) Math.round(255 + (end.getRed() - 255) * a),
                (int) Math.round(255 + (end.getGreen() - 255) * a),
                (int) Math.round(255 + (end.getBlue() - 255) * a));
    }

    private final class Canvas extends JPanel {
        private static final int PAD = 30;

        Canvas() {
            setPreferredSize(new Dimension(720, 720));
            setBackground(Color.WHITE);
            setToolTipText("");
            addMouseMotionListener(new MouseMotionAdapter() {
                @Override public void mouseMoved(MouseEvent e) { setToolTipText(describeNodeAt(e.getX(), e.getY())); }
            });
        }

        private double scale() { return (Math.min(getWidth(), getHeight()) - 2.0 * PAD) / sim.cfg.L(); }

        private String describeNodeAt(int mx, int my) {
            double s = scale();
            for (var n : sim.nodes) {
                int cx = PAD + (int) Math.round(n.x * s), cy = PAD + (int) Math.round(n.y * s);
                if (Math.hypot(mx - cx, my - cy) <= DOT + 2) {
                    return String.format(Locale.ROOT, "sensor %d: %s, started at %.1f C, now %.2f C",
                            n.id, n.isAlive() ? "alive" : "crashed", n.initial, n.estimate());
                }
            }
            return null;
        }

        @Override protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            var g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            var s0 = sim;
            double s = scale();
            int side = (int) Math.round(s0.cfg.L() * s);
            g.setColor(new Color(0xF1EEE6));
            g.fillRect(PAD, PAD, side, side);

            g.setColor(new Color(0xB4BCC6));                                  // links between alive neighbors
            g.setStroke(new BasicStroke(1.2f));
            for (var n : s0.nodes) {
                if (!n.isAlive()) continue;
                for (int id : n.neighbors()) {
                    var o = s0.net.node(id);
                    if (o == null || !o.isAlive() || id < n.id) continue;       // draw each link once
                    g.drawLine(PAD + (int) Math.round(n.x * s), PAD + (int) Math.round(n.y * s),
                            PAD + (int) Math.round(o.x * s), PAD + (int) Math.round(o.y * s));
                }
            }
            for (var n : s0.nodes) {
                int cx = PAD + (int) Math.round(n.x * s), cy = PAD + (int) Math.round(n.y * s);
                if (!n.isAlive()) {
                    g.setColor(new Color(0x8A8F98));
                    g.fillOval(cx - DOT, cy - DOT, 2 * DOT, 2 * DOT);
                    g.setColor(Color.WHITE);
                    g.setStroke(new BasicStroke(3f));
                    g.drawLine(cx - 5, cy - 5, cx + 5, cy + 5);
                    g.drawLine(cx - 5, cy + 5, cx + 5, cy - 5);
                } else {
                    boolean joined = n.id >= s0.cfg.n();
                    g.setColor(colorFor(n.estimate()));
                    g.fillOval(cx - DOT, cy - DOT, 2 * DOT, 2 * DOT);
                    g.setColor(joined ? ORANGE : DARK);
                    g.setStroke(new BasicStroke(joined ? 3.5f : 1.5f));
                    g.drawOval(cx - DOT, cy - DOT, 2 * DOT, 2 * DOT);
                }
            }
        }
    }

    private final class ErrorPlot extends JPanel {
        ErrorPlot() { setPreferredSize(new Dimension(460, 200)); setBackground(Color.WHITE); }

        @Override protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            var g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            var s0 = sim;
            int w = getWidth(), h = getHeight(), left = 46, right = 12, top = 26, bottom = 26;
            double first = s0.history.isEmpty() ? 10 : Math.max(s0.history.getFirst()[1], 1);
            double hiExp = Math.ceil(Math.log10(first)), loExp = -2;
            g.setColor(DARK);
            g.drawString("RMS error (C, log scale)", left, 16);
            for (int d = (int) loExp; d <= (int) hiExp; d++) {
                int y = top + (int) ((hiExp - d) / (hiExp - loExp) * (h - top - bottom));
                g.setColor(new Color(0xE2E5EA));
                g.drawLine(left, y, w - right, y);
                g.setColor(DARK);
                g.drawString("1e" + d, 6, y + 4);
            }
            double dur = s0.cfg.duration().toMillis() / 1000.0;
            g.drawString("0", left, h - 8);
            g.drawString((int) dur + " s", w - right - 34, h - 8);
            g.setColor(ORANGE);
            g.setStroke(new BasicStroke(2f));
            int px = -1, py = -1;
            for (var row : s0.history) {
                double v = Math.max(row[1], Math.pow(10, loExp));
                int x = left + (int) (row[0] / dur * (w - left - right));
                int y = top + (int) ((hiExp - Math.log10(v)) / (hiExp - loExp) * (h - top - bottom));
                if (px >= 0) g.drawLine(px, py, x, y);
                px = x;
                py = y;
            }
        }
    }

    private final class Legend extends JPanel {
        Legend() { setPreferredSize(new Dimension(460, 92)); setBackground(Color.WHITE); }

        @Override protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            var g = (Graphics2D) g0;
            int x0 = 12, bar = 420;
            for (int i = 0; i < bar; i++) {                                    // blue - white - red gradient
                double t = -1 + 2.0 * i / (bar - 1);
                g.setColor(colorFor(sim.trueMean + t * sim.colorScale));
                g.drawLine(x0 + i, 8, x0 + i, 26);
            }
            g.setColor(DARK);
            g.drawString("too cold", x0, 42);
            g.drawString("correct", x0 + bar / 2 - 18, 42);
            g.drawString("too hot", x0 + bar - 38, 42);
            g.drawString("gray X = crashed    orange ring = joined later    hover over a dot for details", x0, 66);
        }
    }

    // ---------- window ----------

    private JSpinner intSpinner(int value, int min, int max, int step, String tip) {
        var s = new JSpinner(new SpinnerNumberModel(value, min, max, step));
        s.setToolTipText(tip);
        controls.add(s);
        return s;
    }

    private JSpinner decimalSpinner(double value, double min, double max, double step, String tip) {
        var s = new JSpinner(new SpinnerNumberModel(value, min, max, step));
        s.setToolTipText(tip);
        controls.add(s);
        return s;
    }

    private JPanel buildControls() {
        var c = sim.cfg;
        algoBox = new JComboBox<>(Algorithm.values());
        algoBox.setSelectedItem(c.algorithm());
        algoBox.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list,
                        value instanceof Algorithm a ? friendly(a) : value, index, selected, focus);
            }
        });
        fieldBox = new JComboBox<>(Field.values());
        fieldBox.setSelectedItem(c.field());
        fieldBox.setRenderer(new DefaultListCellRenderer() {
            @Override public Component getListCellRendererComponent(JList<?> list, Object value, int index,
                                                                    boolean selected, boolean focus) {
                return super.getListCellRendererComponent(list,
                        value instanceof Field f ? friendly(f) : value, index, selected, focus);
            }
        });
        controls.add(algoBox);
        controls.add(fieldBox);

        nSpin = intSpinner(c.n(), 5, 400, 5, "Number of sensors");
        seedSpin = intSpinner((int) c.seed(), 0, 99999, 1, "Fixes the layout and the starting temperatures");
        lossSpin = decimalSpinner(c.lossProbability() * 100, 0, 40, 1, "Chance that any message is dropped, in percent");
        churnSpin = decimalSpinner(c.churnRate(), 0, 10, 0.1, "Crash or join events per second for the whole network");
        tickSpin = intSpinner((int) c.meanTick().toMillis(), 20, 2000, 20, "Average time between a sensor's turns, in ms");
        durSpin = intSpinner((int) c.duration().toSeconds(), 5, 600, 5, "How long the run lasts, in seconds");
        sideSpin = decimalSpinner(c.L(), 50, 2000, 50, "Side of the square area, in meters");
        rangeSpin = decimalSpinner(c.R(), 10, 500, 5, "Radio range, in meters");

        var p = new JPanel(new GridLayout(5, 4, 8, 6));
        p.setBorder(BorderFactory.createEmptyBorder(8, 8, 4, 8));
        p.add(new JLabel("Algorithm"));   p.add(algoBox);   p.add(new JLabel("Start values")); p.add(fieldBox);
        p.add(new JLabel("Sensors"));     p.add(nSpin);     p.add(new JLabel("Seed"));         p.add(seedSpin);
        p.add(new JLabel("Loss (%)"));    p.add(lossSpin);  p.add(new JLabel("Churn (/s)"));   p.add(churnSpin);
        p.add(new JLabel("Tick (ms)"));   p.add(tickSpin);  p.add(new JLabel("Duration (s)")); p.add(durSpin);
        p.add(new JLabel("Area (m)"));    p.add(sideSpin);  p.add(new JLabel("Range (m)"));    p.add(rangeSpin);
        return p;
    }

    private void show() {
        var frame = new JFrame("Gossip averaging demo");
        canvas = new Canvas();
        plot = new ErrorPlot();

        info = new JTextArea(7, 38);
        info.setEditable(false);
        info.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 13));
        info.setBorder(BorderFactory.createEmptyBorder(6, 10, 6, 10));

        resetButton = new JButton("Reset (apply settings)");
        resetButton.addActionListener(e -> reset());
        startButton = new JButton("Start");
        startButton.setFont(startButton.getFont().deriveFont(Font.BOLD, 15f));
        startButton.addActionListener(e -> startRun());
        var buttons = new JPanel(new GridLayout(1, 2, 8, 0));
        buttons.setBorder(BorderFactory.createEmptyBorder(4, 8, 8, 8));
        buttons.add(resetButton);
        buttons.add(startButton);

        var top = new JPanel(new BorderLayout());
        top.add(buildControls(), BorderLayout.NORTH);
        top.add(buttons, BorderLayout.CENTER);
        top.add(info, BorderLayout.SOUTH);

        var south = new JPanel(new BorderLayout());
        south.add(new Legend(), BorderLayout.CENTER);

        var side = new JPanel(new BorderLayout());
        side.add(top, BorderLayout.NORTH);
        side.add(plot, BorderLayout.CENTER);
        side.add(south, BorderLayout.SOUTH);

        frame.add(canvas, BorderLayout.CENTER);
        frame.add(side, BorderLayout.EAST);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { sim.stop(); }
        });
        frame.pack();
        frame.setLocationRelativeTo(null);
        frame.setVisible(true);

        tick();                                      // show the starting colors before Start is pressed
        new Timer(50, e -> tick()).start();
    }

    // ---------- entry point ----------

    private static ExperimentConfig config(String[] args) {
        var kv = new LinkedHashMap<String, String>();
        for (var d : DEFAULTS) { var p = d.split("=", 2); kv.put(p[0], p[1]); }
        for (var a : args) {
            var p = a.split("=", 2);
            if (p.length != 2) throw new IllegalArgumentException("Use key=value, got: " + a);
            kv.put(p[0], p[1]);
        }
        return ExperimentConfig.fromArgs(kv.entrySet().stream().map(e -> e.getKey() + "=" + e.getValue()).toArray(String[]::new));
    }

    static void main(String[] args) {
        var cfg = config(args);
        SwingUtilities.invokeLater(() -> new DemoApp(cfg).show());
    }
}