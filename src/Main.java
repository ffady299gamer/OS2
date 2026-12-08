import javax.swing.*;
import javax.swing.table.DefaultTableModel;
import java.awt.*;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Operating Systems 2 - N-Queens Problem (multithreaded + GUI)
 *
 * Idea: the N first-row positions of the queen split the search into N independent
 * sub-problems ("tasks"). T worker threads grab tasks dynamically from a shared counter.
 *
 * OS concepts used:
 *  - Threads            : Thread + join()
 *  - Atomic operations  : AtomicInteger.getAndIncrement() = lock-free task distribution
 *  - Mutual exclusion   : synchronized(store) protects the shared list of solutions
 *  - Producer/Consumer  : workers (producers) -> BlockingQueue -> GUI timer (consumer)
 *  - Visibility         : volatile fields for stop flag and live statistics
 *  - Thread-safe GUI    : Swing is touched ONLY from the Event Dispatch Thread
 */
public class Main extends JFrame {

    static final int STORE_LIMIT = 5000;   // max solutions kept for browsing

    // ------------------------------------------------------------------
    // Per-worker statistics (each worker writes only its own object,
    // the GUI only reads -> volatile is enough, no lock needed)
    // ------------------------------------------------------------------
    static class WorkerStats {
        volatile long found = 0;
        volatile int tasksDone = 0;
        volatile int currentCol = -1;
        volatile String state = "Idle";
    }

    // ------------------------------------------------------------------
    // The solver: all the multithreading logic lives here
    // ------------------------------------------------------------------
    static class Solver {
        final int n, threads, mask;

        // shared state between threads
        final AtomicInteger nextCol = new AtomicInteger(0);   // next unclaimed first-row column
        final AtomicInteger colsDone = new AtomicInteger(0);  // finished tasks (for progress bar)
        final List<int[]> store = new ArrayList<>();          // guarded by synchronized(store)
        volatile int storedCount = 0;
        final BlockingQueue<int[]> liveQueue = new ArrayBlockingQueue<>(256); // worker -> GUI
        volatile boolean stop = false;
        volatile boolean finished = false;
        volatile long elapsedMs = 0;

        final WorkerStats[] stats;
        final Thread[] workers;

        Solver(int n, int threads) {
            this.n = n;
            this.threads = threads;
            this.mask = (1 << n) - 1;
            stats = new WorkerStats[threads];
            workers = new Thread[threads];
            for (int i = 0; i < threads; i++) {
                final int id = i;
                stats[i] = new WorkerStats();
                workers[i] = new Thread(() -> work(id), "Worker-" + (i + 1));
            }
        }

        /** Starts a coordinator thread that starts the workers, joins them, and notifies the GUI. */
        void start(Runnable onFinish) {
            Thread coordinator = new Thread(() -> {
                long t0 = System.nanoTime();
                for (Thread w : workers) w.start();
                for (Thread w : workers) {
                    try { w.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                elapsedMs = (System.nanoTime() - t0) / 1_000_000;
                finished = true;
                SwingUtilities.invokeLater(onFinish);   // back to the GUI thread
            }, "Coordinator");
            coordinator.start();
        }

        /** Worker loop: keep claiming first-row columns until none are left. */
        private void work(int id) {
            WorkerStats ws = stats[id];
            int[] board = new int[n];
            while (!stop) {
                int c = nextCol.getAndIncrement();      // atomic: no two threads get the same column
                if (c >= n) break;
                ws.currentCol = c;
                ws.state = "Running";
                int bit = 1 << c;
                board[0] = c;
                place(1, bit, (bit << 1) & mask, bit >> 1, board, ws);
                ws.tasksDone++;                          // single writer -> safe
                colsDone.incrementAndGet();
            }
            ws.currentCol = -1;
            ws.state = stop ? "Stopped" : "Finished";
        }

        /** Bitmask backtracking. cols/d1/d2 = attacked columns / diagonals for the current row. */
        private void place(int row, int cols, int d1, int d2, int[] board, WorkerStats ws) {
            if (row == n) { report(board, ws); return; }
            if (stop) return;
            int avail = ~(cols | d1 | d2) & mask;       // safe squares in this row
            while (avail != 0) {
                int bit = avail & -avail;               // lowest safe square
                avail ^= bit;
                board[row] = Integer.numberOfTrailingZeros(bit);
                place(row + 1, cols | bit, ((d1 | bit) << 1) & mask, (d2 | bit) >> 1, board, ws);
            }
        }

        /** A full solution was found. */
        private void report(int[] board, WorkerStats ws) {
            ws.found++;
            if (storedCount < STORE_LIMIT) {
                synchronized (store) {                  // critical section: shared list
                    if (store.size() < STORE_LIMIT) {
                        store.add(board.clone());
                        storedCount = store.size();
                    }
                }
            }
            if (liveQueue.remainingCapacity() > 0) {    // non-blocking: never slow the workers down
                liveQueue.offer(board.clone());
            }
        }

        long totalFound() {
            long t = 0;
            for (WorkerStats s : stats) t += s.found;
            return t;
        }
    }

    // ------------------------------------------------------------------
    // GUI
    // ------------------------------------------------------------------
    static class BoardPanel extends JPanel {
        private int[] solution;
        private int n = 8;

        void setSolution(int n, int[] sol) {
            this.n = n;
            this.solution = sol;
            repaint();
        }

        @Override
        protected void paintComponent(Graphics g0) {
            super.paintComponent(g0);
            Graphics2D g = (Graphics2D) g0;
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            int size = Math.min(getWidth(), getHeight()) - 20;
            int cell = Math.max(1, size / n);
            int x0 = (getWidth() - cell * n) / 2, y0 = (getHeight() - cell * n) / 2;
            for (int r = 0; r < n; r++)
                for (int c = 0; c < n; c++) {
                    g.setColor(((r + c) & 1) == 0 ? new Color(240, 217, 181) : new Color(181, 136, 99));
                    g.fillRect(x0 + c * cell, y0 + r * cell, cell, cell);
                }
            if (solution == null) return;
            int d = (int) (cell * 0.7), off = (cell - d) / 2;
            g.setFont(new Font("SansSerif", Font.BOLD, Math.max(8, d / 2)));
            for (int r = 0; r < n && r < solution.length; r++) {
                int px = x0 + solution[r] * cell + off, py = y0 + r * cell + off;
                g.setColor(new Color(200, 30, 30));
                g.fillOval(px, py, d, d);
                g.setColor(Color.WHITE);
                FontMetrics fm = g.getFontMetrics();
                g.drawString("Q", px + (d - fm.stringWidth("Q")) / 2, py + (d + fm.getAscent()) / 2 - 3);
            }
        }
    }

    private final JSpinner nSpinner = new JSpinner(new SpinnerNumberModel(8, 1, 15, 1));
    private final JSpinner threadSpinner = new JSpinner(
            new SpinnerNumberModel(Math.min(4, Runtime.getRuntime().availableProcessors()), 1, 16, 1));
    private final JButton startBtn = new JButton("Start");
    private final JButton stopBtn = new JButton("Stop");
    private final JButton prevBtn = new JButton("< Prev");
    private final JButton nextBtn = new JButton("Next >");
    private final JLabel statusLbl = new JLabel("Ready");
    private final JLabel browseLbl = new JLabel(" ");
    private final JProgressBar progress = new JProgressBar();
    private final BoardPanel boardPanel = new BoardPanel();
    private final DefaultTableModel model = new DefaultTableModel(
            new String[]{"Thread", "Column", "Tasks done", "Solutions", "State"}, 0) {
        @Override public boolean isCellEditable(int r, int c) { return false; }
    };
    private final JTextArea log = new JTextArea(6, 30);

    private Solver solver;
    private int browseIdx = 0;
    private final Timer uiTimer = new Timer(60, e -> tick());   // Swing timer runs on the EDT

    public Main() {
        super("N-Queens - Multithreaded Solver (OS2)");
        setDefaultCloseOperation(EXIT_ON_CLOSE);

        JPanel top = new JPanel(new FlowLayout(FlowLayout.LEFT));
        top.add(new JLabel("N (board size):")); top.add(nSpinner);
        top.add(new JLabel("Threads:")); top.add(threadSpinner);
        top.add(startBtn); top.add(stopBtn);
        stopBtn.setEnabled(false);

        JTable table = new JTable(model);
        JPanel right = new JPanel(new BorderLayout(5, 5));
        right.setPreferredSize(new Dimension(380, 0));
        right.add(new JScrollPane(table), BorderLayout.CENTER);
        log.setEditable(false);
        JScrollPane logScroll = new JScrollPane(log);
        logScroll.setBorder(BorderFactory.createTitledBorder("Run history (compare 1 thread vs many)"));
        right.add(logScroll, BorderLayout.SOUTH);

        JPanel browse = new JPanel(new FlowLayout(FlowLayout.CENTER));
        browse.add(prevBtn); browse.add(browseLbl); browse.add(nextBtn);
        prevBtn.setEnabled(false); nextBtn.setEnabled(false);
        JPanel center = new JPanel(new BorderLayout());
        center.add(boardPanel, BorderLayout.CENTER);
        center.add(browse, BorderLayout.SOUTH);

        JPanel bottom = new JPanel(new BorderLayout(8, 0));
        bottom.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        bottom.add(statusLbl, BorderLayout.WEST);
        bottom.add(progress, BorderLayout.CENTER);
        progress.setStringPainted(true);

        add(top, BorderLayout.NORTH);
        add(center, BorderLayout.CENTER);
        add(right, BorderLayout.EAST);
        add(bottom, BorderLayout.SOUTH);

        startBtn.addActionListener(e -> startRun());
        stopBtn.addActionListener(e -> { if (solver != null) solver.stop = true; });
        prevBtn.addActionListener(e -> showStored(browseIdx - 1));
        nextBtn.addActionListener(e -> showStored(browseIdx + 1));

        setSize(1050, 650);
        setLocationRelativeTo(null);
    }

    private void startRun() {
        int n = (Integer) nSpinner.getValue();
        int t = (Integer) threadSpinner.getValue();
        solver = new Solver(n, t);

        model.setRowCount(0);
        for (int i = 0; i < t; i++) model.addRow(new Object[]{"Worker-" + (i + 1), "-", 0, 0, "Idle"});
        progress.setMaximum(n);
        progress.setValue(0);
        boardPanel.setSolution(n, null);
        browseLbl.setText(" ");
        setControls(true);
        statusLbl.setText("Running...");

        uiTimer.start();
        solver.start(this::onFinished);
    }

    /** Runs on the EDT every 60 ms: reads shared state and refreshes the GUI (real-time update). */
    private void tick() {
        Solver s = solver;
        if (s == null) return;
        for (int i = 0; i < s.threads; i++) {
            WorkerStats ws = s.stats[i];
            model.setValueAt(ws.currentCol < 0 ? "-" : ws.currentCol, i, 1);
            model.setValueAt(ws.tasksDone, i, 2);
            model.setValueAt(ws.found, i, 3);
            model.setValueAt(ws.state, i, 4);
        }
        progress.setValue(s.colsDone.get());
        if (!s.finished) {
            statusLbl.setText("Running...  solutions so far: " + s.totalFound());
            int[] last = null, x;
            while ((x = s.liveQueue.poll()) != null) last = x;      // consumer side of the queue
            if (last != null) boardPanel.setSolution(s.n, last);
        }
    }

    private void onFinished() {
        uiTimer.stop();
        tick();
        Solver s = solver;
        boolean stopped = s.stop;
        statusLbl.setText((stopped ? "Stopped. " : "Done. ") + "Solutions: " + s.totalFound()
                + " | Time: " + s.elapsedMs + " ms");
        log.append("N=" + s.n + ", threads=" + s.threads + " -> " + s.totalFound()
                + " solutions in " + s.elapsedMs + " ms" + (stopped ? " (stopped)" : "") + "\n");
        setControls(false);
        if (s.storedCount > 0) showStored(0);
    }

    private void showStored(int idx) {
        Solver s = solver;
        int size = s.storedCount;
        if (size == 0) return;
        browseIdx = Math.max(0, Math.min(size - 1, idx));
        int[] sol;
        synchronized (s.store) { sol = s.store.get(browseIdx); }
        boardPanel.setSolution(s.n, sol);
        browseLbl.setText("Solution " + (browseIdx + 1) + " / " + size
                + (s.totalFound() > size ? " (stored)" : ""));
        prevBtn.setEnabled(browseIdx > 0);
        nextBtn.setEnabled(browseIdx < size - 1);
    }

    private void setControls(boolean running) {
        startBtn.setEnabled(!running);
        stopBtn.setEnabled(running);
        nSpinner.setEnabled(!running);
        threadSpinner.setEnabled(!running);
        if (running) { prevBtn.setEnabled(false); nextBtn.setEnabled(false); }
    }

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> new Main().setVisible(true));
    }
}
