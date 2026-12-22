package com.lavyoung.ai.linkssh.execution;

/**
 * 表达交互终端的字符网格尺寸，用于首次打开和后续窗口调整。
 *
 * <p>尺寸单位为字符列数与行数，不是像素。最小值为 1，
 * 上限是 LinkSSH 当前允许的产品约束，不是 SSH 协议的最大值。
 * 该值对象不负责前端隐藏面板时的尺寸测量和事件合并。</p>
 *
 * @param columns 每行可显示的字符列数，范围为 1 至 {@value #MAX_COLUMNS}
 * @param rows    可显示的字符行数，范围为 1 至 {@value #MAX_ROWS}
 * @author <a href="mailto:lavyoung1325@outlook.com">lavyoung</a>
 * @since 0.1.0
 */
public record SshTerminalSize(int columns, int rows) {

    /**
     * 单行允许的最大字符列数，打开和调整尺寸共用此约束。
     */
    public static final int MAX_COLUMNS = 1_000;

    /**
     * 允许的最大字符行数，不表示输出缓冲区容量。
     */
    public static final int MAX_ROWS = 1_000;


    /**
     * 创建范围合法的终端尺寸，不静默截断输入。
     *
     * @throws IllegalArgumentException 当列数或行数超出允许范围时抛出
     */
    public SshTerminalSize {
        if (columns < 1 || columns > MAX_COLUMNS) {
            throw new IllegalArgumentException("SSH terminal columns are outside the allowed range");
        }

        if (rows < 1 || rows > MAX_ROWS) {
            throw new IllegalArgumentException("SSH terminal rows are outside the allowed range");
        }
    }
}
