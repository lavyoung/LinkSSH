import java.io.DataOutputStream;
import java.nio.channels.FileChannel;
import java.nio.channels.FileLock;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.Arrays;

/** 仅验证原生启动协议，不加载 Spring、数据库、密钥链或 SSH。 */
public final class LocalBackendFixture {
    public static void main(String[] args) throws Exception {
        Path jar = Path.of(LocalBackendFixture.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path report = Path.of(jar + ".report");
        Path lockFile = Path.of(jar + ".lock");
        byte[] frame = System.in.readNBytes(37);
        boolean valid;
        try {
            valid = frame.length == 37 && frame[0] == 'L' && frame[1] == 'S'
                    && frame[2] == 'A' && frame[3] == 'S' && frame[4] == 1;
        } finally {
            Arrays.fill(frame, (byte) 0);
        }
        boolean eof = System.in.read() == -1;
        Path dataRoot = jar.getParent().resolve("应用 数据");
        boolean arguments = Arrays.equals(args, new String[] {
                "--spring.profiles.active=local-windows", "--server.address=127.0.0.1", "--server.port=0",
                "--linkssh.storage.directory=" + dataRoot.resolve("data"),
                "--linkssh.credentials.directory=" + dataRoot.resolve("credentials")
        }) && Files.isDirectory(dataRoot);
        try (FileChannel channel = FileChannel.open(lockFile, StandardOpenOption.CREATE, StandardOpenOption.WRITE);
             FileLock lock = channel.lock()) {
            Files.writeString(report, "frame=" + valid + "\narguments=" + arguments + "\neof=" + eof + "\n");
            String name = jar.getFileName().toString();
            if (name.startsWith("no-ready")) {
                return;
            }
            if (name.startsWith("timeout")) {
                Thread.sleep(60_000);
                return;
            }
            DataOutputStream ready = new DataOutputStream(System.out);
            ready.writeInt(name.startsWith("invalid") ? 0x58585858 : 0x4C535244);
            ready.writeByte(1);
            ready.writeShort(49152);
            ready.flush();
            if (name.startsWith("exit")) {
                Thread.sleep(500);
            } else {
                Thread.sleep(60_000);
            }
        }
        System.exit(7);
    }
}
