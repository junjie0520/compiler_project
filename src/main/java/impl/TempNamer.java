package impl;

/** 统一命名临时值 / 基本块，避免 B、C 各自命名冲突。 */
public final class TempNamer {
    private int temp = 0;
    private int value = 0;
    private int block = 0;
    private int param = 0;

    public void reset() { temp = value = block = param = 0; }

    public String newTemp()  { return "%t" + (temp++); }
    public String newValue() { return "%v" + (value++); }
    public String newBlock() { return "bb" + (block++); }   // 标签不带 %
    public String newParam() { return "%p" + (param++); }
}