package impl;

/** Hands out unique names for temporaries and basic block labels. */
public final class TempNamer {
    private int temp = 0;
    private int value = 0;
    private int block = 0;
    private int param = 0;

    public void reset() { temp = value = block = param = 0; }

    public String newTemp()  { return "%t" + (temp++); }
    public String newValue() { return "%v" + (value++); }
    public String newBlock() { return "bb" + (block++); }   // labels carry no %
    public String newParam() { return "%p" + (param++); }
}