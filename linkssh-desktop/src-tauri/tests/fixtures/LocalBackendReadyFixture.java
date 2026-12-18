import java.io.DataOutputStream;

/** 只向真实子进程管道输出测试帧，不加载 Spring 或访问业务资源。 */
public final class LocalBackendReadyFixture {
    public static void main(String[] args) throws Exception {
        String mode = args[0];
        if (mode.equals("blocked")) {
            Thread.sleep(20_000);
            return;
        }

        int value = Integer.parseInt(args[1]);
        byte[] frame = new byte[] {'L', 'S', 'R', 'D', 1, (byte) (value >>> 8), (byte) value};
        if (mode.equals("bad-magic")) {
            frame[0] = 'X';
        } else if (mode.equals("bad-version")) {
            frame[4] = 2;
        } else if (mode.equals("noise")) {
            frame = new byte[] {'n', 'o', 'i', 's', 'e', '!', '!'};
        } else if (mode.equals("late")) {
            Thread.sleep(250);
        }

        DataOutputStream output = new DataOutputStream(System.out);
        if (mode.equals("truncated")) {
            output.write(frame, 0, value);
            output.flush();
            return;
        }
        if (mode.equals("chunks")) {
            for (byte part : frame) {
                output.writeByte(part);
                output.flush();
                Thread.sleep(3);
            }
        } else {
            output.write(frame);
            output.flush();
        }
        if (!mode.equals("late")) {
            Thread.sleep(20_000);
        }
    }
}
