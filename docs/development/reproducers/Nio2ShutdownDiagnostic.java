import org.apache.sshd.common.io.nio2.Nio2ServiceFactoryFactory;
import org.apache.sshd.common.keyprovider.KeyPairProvider;
import org.apache.sshd.common.util.threads.CloseableExecutorService;
import org.apache.sshd.common.util.threads.NoCloseExecutor;
import org.apache.sshd.common.util.threads.ThreadUtils;
import org.apache.sshd.server.SshServer;

import java.net.InetSocketAddress;
import java.nio.channels.AsynchronousChannelGroup;
import java.nio.channels.AsynchronousServerSocketChannel;
import java.nio.channels.AsynchronousSocketChannel;
import java.nio.channels.CompletionHandler;
import java.time.Duration;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 在独立 JVM 中定位 Windows NIO2 监听器关闭竞争，不参与生产装配。
 *
 * <p>只绑定环回随机端口，不建立连接或执行 SSH 握手。诊断捕获仍打印原始栈，
 * 不作为异常屏蔽或修复策略。</p>
 *
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @version 0.1.0
 */
public final class Nio2ShutdownDiagnostic {
    private static final AtomicInteger background = new AtomicInteger();
    private static final AtomicInteger lateSubmissions = new AtomicInteger();
    private static final AtomicInteger lateWhilePoolRunning = new AtomicInteger();
    private static final ConcurrentLinkedQueue<String> events = new ConcurrentLinkedQueue<>();

    public static void main(String[] args) throws Exception {
        Thread.UncaughtExceptionHandler previous = Thread.getDefaultUncaughtExceptionHandler();
        Thread.setDefaultUncaughtExceptionHandler((thread, failure) -> {
            background.incrementAndGet();
            System.err.println("DIAGNOSTIC_UNCAUGHT thread=" + thread.getName());
            failure.printStackTrace(System.err);
        });
        try {
            diagnose(args);
        } finally {
            Thread.setDefaultUncaughtExceptionHandler(previous);
        }
    }

    private static void diagnose(String[] args) throws Exception {
        String mode = args.length == 0 ? "server" : args[0];
        int iterations = args.length < 2 ? 100 : Integer.parseInt(args[1]);
        if ((!mode.equals("server") && !mode.equals("wrapped") && !mode.equals("raw")) || iterations < 1) {
            throw new IllegalArgumentException("Use server, wrapped or raw with a positive iteration count");
        }
        for (int iteration = 0; iteration < iterations; iteration++) {
            if (mode.equals("server")) {
                SshServer server = SshServer.setUpDefaultServer();
                server.setIoServiceFactoryFactory(new Nio2ServiceFactoryFactory());
                server.setHost("127.0.0.1");
                server.setPort(0);
                server.setKeyPairProvider(KeyPairProvider.EMPTY_KEYPAIR_PROVIDER);
                server.start();
                server.stop(false);
            } else {
                nio(iteration, mode.equals("raw"));
            }
        }
        long started = System.nanoTime();
        while (Thread.getAllStackTraces().values().stream().anyMatch(stack ->
            java.util.Arrays.stream(stack).anyMatch(frame -> frame.getClassName().equals("sun.nio.ch.Iocp$EventHandlerTask")))) {
            if (System.nanoTime() - started > Duration.ofSeconds(10).toNanos()) {
                throw new IllegalStateException("Diagnostic IOCP workers did not terminate within budget");
            }
            Thread.sleep(1);
        }
        System.out.println("MODE=" + mode + "; ITERATIONS=" + iterations + "; BACKGROUND_FAILURES="
            + background.get() + "; LATE_SUBMISSIONS=" + lateSubmissions.get()
            + "; LATE_WHILE_POOL_RUNNING=" + lateWhilePoolRunning.get());
        int printed = 0;
        for (String event : events) {
            if (printed++ >= 8) break;
            System.out.println(event);
        }
    }

    private static void nio(int iteration, boolean raw) throws Exception {
        CloseableExecutorService executor = ThreadUtils.newFixedThreadPool("diagnostic-nio-" + iteration, 2);
        TrackingExecutor protectedExecutor = new TrackingExecutor(executor, iteration);
        AsynchronousChannelGroup group = AsynchronousChannelGroup.withThreadPool(raw ? executor : protectedExecutor);
        AsynchronousServerSocketChannel server = AsynchronousServerSocketChannel.open(group);
        server.bind(new InetSocketAddress("127.0.0.1", 0));
        server.accept(null, new CompletionHandler<AsynchronousSocketChannel, Object>() {
            @Override
            public void completed(AsynchronousSocketChannel channel, Object attachment) {
                try {
                    channel.close();
                } catch (java.io.IOException failure) {
                    throw new java.io.UncheckedIOException(failure);
                }
            }

            @Override
            public void failed(Throwable failure, Object attachment) {
                // 正常监听器取消会进入这里，回调成功送达即表明调度未丢失。
            }
        });
        server.close();
        group.shutdownNow();
        group.awaitTermination(5, TimeUnit.SECONDS);
        executor.shutdownNow();
        if (!executor.awaitTermination(5, TimeUnit.SECONDS)) {
            throw new AssertionError("Diagnostic executor did not terminate");
        }
    }

    /**
     * 记录保护包装已关闭但真实线程池尚存活时的迟到回调提交。
     *
     * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
     * @version 0.1.0
     */
    private static final class TrackingExecutor extends NoCloseExecutor {
        private final CloseableExecutorService underlying;
        private final int iteration;

        private TrackingExecutor(CloseableExecutorService underlying, int iteration) {
            super(underlying);
            this.underlying = underlying;
            this.iteration = iteration;
        }

        @Override
        public void execute(Runnable command) {
            if (isShutdown()) {
                boolean underlyingShutdown = underlying.isShutdown();
                lateSubmissions.incrementAndGet();
                if (!underlyingShutdown) lateWhilePoolRunning.incrementAndGet();
                events.add("LATE iteration=" + iteration + "; wrapperShutdown=" + isShutdown()
                    + "; underlyingShutdown=" + underlyingShutdown
                    + "; submitter=" + Thread.currentThread().getName());
            }
            super.execute(command);
        }
    }
}
