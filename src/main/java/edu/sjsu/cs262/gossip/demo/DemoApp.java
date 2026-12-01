package edu.sjsu.cs262.gossip.demo;

import edu.sjsu.cs262.gossip.churn.ChurnController;
import edu.sjsu.cs262.gossip.config.ExperimentConfig;
import edu.sjsu.cs262.gossip.data.TemperatureField;
import edu.sjsu.cs262.gossip.net.Network;
import edu.sjsu.cs262.gossip.node.GossipNode;
import edu.sjsu.cs262.gossip.node.MomentumNode;
import edu.sjsu.cs262.gossip.node.NodeFactory;
import edu.sjsu.cs262.gossip.node.PairwiseNode;
import edu.sjsu.cs262.gossip.node.PushSumNode;
import edu.sjsu.cs262.gossip.node.PushSumTakeBackNode;
import edu.sjsu.cs262.gossip.sim.SimClock;
import edu.sjsu.cs262.gossip.topology.GraphBuilder;
import edu.sjsu.cs262.gossip.topology.GraphChecks;

import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JPanel;
import javax.swing.JTextArea;
import javax.swing.SwingUtilities;
import javax.swing.Timer;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.event.MouseEvent;
import java.awt.event.MouseMotionAdapter;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * A visual demo of ONE small simulation. Nothing is written to results/.
 * Each dot is a sensor, colored by its current estimate compared with the true average:
 * blue = too cold, white = correct, red = too hot. Gray X = crashed. Orange ring = joined during the run.
 * <p>
 * Run (after mvn -q compile):
 *   java -cp target\classes edu.sjsu.cs262.gossip.demo.DemoApp
 * Override any setting with key=value, for example:
 *   java -cp target\classes edu.sjsu.cs262.gossip.demo.DemoApp algorithm=PUSH_SUM loss=0.1 churn=0.5 seed=3
 * The seed fixes the sensor layout and starting temperatures. Message timing, loss and churn are still random.
 */
public final class DemoApp {

    // Small and slow, so it is easy to watch.
    private static final String[] DEFAULTS = {
            "n=60", "L=300", "R=60", "seed=7", "tickMs=300", "durationSec=60",
            "field=HALF", "algorithm=PUSH_SUM_TB", "loss=0.05", "churn=0.3"};

    private static final Color BLUE = new Color(0x3B82F6), RED = new Color(0xEF4444);
    private static final Color DARK = new Color(0x16202E), ORANGE = new Color(0xD9672A);
    private static final int DOT = 11;   // dot radius in pixels

    private final ExperimentConfig cfg;
    private final CopyOnWriteArrayList<GossipNode> nodes = new CopyOnWriteArrayList<>();
    private final Network net;
    private final NodeFactory factory;
    private final double trueMean;
    private final double colorScale;
    private ChurnController churn;
    private boolean running, finished;
    private long startNanos;
    private long lastSampleNanos;
    private final List<double[]> history = new ArrayList<>();   // {seconds, rms error}; used on the UI thread only

    private JTextArea info;
    private JButton startButton;
    private JPanel canvas, plot;

    private DemoApp(ExperimentConfig cfg) {
        this.cfg = cfg;
        GraphBuilder.Graph g = null;
        for (int attempt = 0; attempt < 200 && g == null; attempt++) {     // new layout until the graph is connected
            var candidate = GraphBuilder.build(cfg, attempt);
            if (GraphChecks.isConnected(candidate)) g = candidate;
        }
        if (g == null) throw new IllegalStateException("No connected graph found. Increase R or n.");

        var readings = TemperatureField.generate(g, cfg);
        this.trueMean = readings.mean();
        double maxDev = 1;
        for (double v : readings.values()) maxDev = Math.max(maxDev, Math.abs(v - trueMean));
        this.colorScale = maxDev;                                          // the most extreme starting reading = full color

        this.net = new Network(cfg.lossProbability());
        var clock = new SimClock(cfg.meanTick().toNanos());
        this.factory = (id, x, y, v) -> switch (cfg.algorithm()) {
            case PAIRWISE -> new PairwiseNode(id, x, y, v, net, clock, cfg.seed());
            case PUSH_SUM -> new PushSumNode(id, x, y, v, net, clock, cfg.seed());
            case PUSH_SUM_TB -> new PushSumTakeBackNode(id, x, y, v, net, clock, cfg.seed());
            case MOMENTUM -> new MomentumNode(id, x, y, v, net, clock, cfg.seed());
        };
        for (int i = 0; i < g.size(); i++) {
            var node = factory.create(i, g.x()[i], g.y()[i], readings.values()[i]);
            node.setNeighbors(g.neighbors()[i]);
            net.register(node);
            nodes.add(node);
        }
    }

    // ---------- simulation control (called on the UI thread) ----------

    private void startRun() {
        if (running || finished) return;
        running = true;
        startNanos = lastSampleNanos = System.nanoTime();
        nodes.forEach(GossipNode::start);
        if (cfg.churnRate() > 0) {
            churn = new ChurnController(cfg, nodes, net, factory);
            churn.start();
        }
        startButton.setEnabled(false);
        startButton.setText("Running...");
    }

    private void stopRun() {
        if (!running) return;
        running = false;
        finished = true;
        if (churn != null) churn.close();
        nodes.forEach(GossipNode::stop);      // stop, not crash: sensors keep their final colors
        startButton.setText("Finished");
    }

    private double elapsedSec() { return (System.nanoTime() - startNanos) / 1e9; }

    /** {rms error, bias, alive count} over alive sensors, against the original true average. */
    private double[] measure() {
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

    private void tick() {
        double t = running ? elapsedSec() : (finished ? cfg.duration().toMillis() / 1000.0 : 0);
        double[] m = measure();
        if (running) {
            if (System.nanoTime() - lastSampleNanos >= 250_000_000L && !Double.isNaN(m[0])) {
                history.add(new double[]{t, m[0]});
                lastSampleNanos = System.nanoTime();
            }
            if (t >= cfg.duration().toMillis() / 1000.0) stopRun();
        }
        var s = net.stats();
        double tickSec = cfg.meanTick().toMillis() / 1000.0;
        info.setText(String.format(Locale.ROOT,
                "Algorithm:     %s%n" +
                        "True average:  %.2f C%n" +
                        "Time:          %.1f / %d s  (%.0f ticks)%n" +
                        "Alive sensors: %.0f%n" +
                        "RMS error:     %.3f C%n" +
                        "Bias:          %+.3f C%n" +
                        "Messages sent: %,d   lost: %,d%n" +
                        "Loss: %.0f%%   churn: %.2f events/s",
                cfg.algorithm(), trueMean, t, cfg.duration().toSeconds(), t / tickSec,
                m[2], m[0], m[1], s.sent(), s.lost() + s.toDead(),
                cfg.lossProbability() * 100, cfg.churnRate()));
        canvas.repaint();
        plot.repaint();
    }

    // ---------- drawing ----------

    private Color colorFor(double estimate) {
        double t = Math.clamp((estimate - trueMean) / colorScale, -1, 1);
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

        private double scale() { return (Math.min(getWidth(), getHeight()) - 2.0 * PAD) / cfg.L(); }

        private String describeNodeAt(int mx, int my) {
            double s = scale();
            for (var n : nodes) {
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
            double s = scale();
            int side = (int) Math.round(cfg.L() * s);
            g.setColor(new Color(0xF1EEE6));
            g.fillRect(PAD, PAD, side, side);

            g.setColor(new Color(0xB4BCC6));                                  // links between alive neighbors
            g.setStroke(new BasicStroke(1.2f));
            for (var n : nodes) {
                if (!n.isAlive()) continue;
                for (int id : n.neighbors()) {
                    var o = net.node(id);
                    if (o == null || !o.isAlive() || id < n.id) continue;       // draw each link once
                    g.drawLine(PAD + (int) Math.round(n.x * s), PAD + (int) Math.round(n.y * s),
                            PAD + (int) Math.round(o.x * s), PAD + (int) Math.round(o.y * s));
                }
            }
            for (var n : nodes) {
                int cx = PAD + (int) Math.round(n.x * s), cy = PAD + (int) Math.round(n.y * s);
                if (!n.isAlive()) {
                    g.setColor(new Color(0x8A8F98));
                    g.fillOval(cx - DOT, cy - DOT, 2 * DOT, 2 * DOT);
                    g.setColor(Color.WHITE);
                    g.setStroke(new BasicStroke(3f));
                    g.drawLine(cx - 5, cy - 5, cx + 5, cy + 5);
                    g.drawLine(cx - 5, cy + 5, cx + 5, cy - 5);
                } else {
                    boolean joined = n.id >= cfg.n();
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
        ErrorPlot() { setPreferredSize(new Dimension(380, 230)); setBackground(Color.WHITE); }

        @Override protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            var g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int w = getWidth(), h = getHeight(), left = 46, right = 12, top = 26, bottom = 26;
            double first = history.isEmpty() ? 10 : Math.max(history.getFirst()[1], 1);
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
            double dur = cfg.duration().toMillis() / 1000.0;
            g.drawString("0", left, h - 8);
            g.drawString((int) dur + " s", w - right - 34, h - 8);
            g.setColor(ORANGE);
            g.setStroke(new BasicStroke(2f));
            int px = -1, py = -1;
            for (var row : history) {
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
        Legend() { setPreferredSize(new Dimension(380, 96)); setBackground(Color.WHITE); }

        @Override protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            var g = (Graphics2D) g0;
            int x0 = 12, bar = 340;
            for (int i = 0; i < bar; i++) {                                    // blue - white - red gradient
                double t = -1 + 2.0 * i / (bar - 1);
                g.setColor(colorFor(trueMean + t * colorScale));
                g.drawLine(x0 + i, 8, x0 + i, 26);
            }
            g.setColor(DARK);
            g.drawString("too cold", x0, 42);
            g.drawString("correct", x0 + bar / 2 - 18, 42);
            g.drawString("too hot", x0 + bar - 38, 42);
            g.drawString("gray X = crashed    orange ring = joined later", x0, 66);
            g.drawString("hover over a dot for its values", x0, 84);
        }
    }

    // ---------- window ----------

    private void show() {
        var frame = new JFrame("Gossip averaging demo");
        canvas = new Canvas();
        plot = new ErrorPlot();

        info = new JTextArea(9, 34);
        info.setEditable(false);
        info.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 14));
        info.setBorder(BorderFactory.createEmptyBorder(8, 10, 8, 10));

        startButton = new JButton("Start");
        startButton.setFont(startButton.getFont().deriveFont(Font.BOLD, 16f));
        startButton.addActionListener(e -> startRun());

        var south = new JPanel(new BorderLayout());
        south.add(new Legend(), BorderLayout.CENTER);
        south.add(startButton, BorderLayout.SOUTH);

        var side = new JPanel(new BorderLayout());
        side.add(info, BorderLayout.NORTH);
        side.add(plot, BorderLayout.CENTER);
        side.add(south, BorderLayout.SOUTH);

        frame.add(canvas, BorderLayout.CENTER);
        frame.add(side, BorderLayout.EAST);
        frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
        frame.addWindowListener(new WindowAdapter() {
            @Override public void windowClosing(WindowEvent e) { stopRun(); }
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
        System.out.println(cfg);
        SwingUtilities.invokeLater(() -> new DemoApp(cfg).show());
    }
}
