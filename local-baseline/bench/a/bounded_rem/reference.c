int read(void); // 声明读取函数
int write(int); // 声明输出函数
int main0(void) { // 主函数入口
    int repeats = read(); // 读取外层次数
    int x = read(); // 读取无界被除数
    int r = 0; // 外层循环计数
    int total = 0; // 累计总和
    int i = 0; // 有界循环计数
    int j = 0; // 无界路径计数
    while (r < repeats) { // 外层循环
        i = 0; // 重置有界计数
        while (i < 194) { // 固定上界循环
            if (i >= 0) { // 非负保护条件
                total = total + i % 97; // 有界余数累加
            } // 结束保护条件
            i = i + 1; // 内层计数加一
        } // 结束有界循环
        j = 0; // 重置无界计数
        while (j < 400) { // 固定次数循环
            total = total + x % 97; // 无界余数累加
            j = j + 1; // 无界计数加一
        } // 结束无界循环
        r = r + 1; // 外层计数加一
    } // 结束外层循环
    write(total); // 输出总和
    return 0; // 正常返回
} // 结束主函数
