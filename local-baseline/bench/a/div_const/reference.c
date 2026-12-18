int read(void); // 声明读取函数
int write(int); // 声明输出函数
int main0(void) { // 主函数入口
    int n = read(); // 读取迭代次数
    int seed = read(); // 读取初始偏移
    int half = n / 2; // 计算中点偏移
    int i = 0; // 循环计数
    int sum = 0; // 累计商之和
    int x = 0; // 跨零被除数
    while (i < n) { // 主循环
        x = i - half + seed; // 构造跨零被除数
        sum = sum + x / 3 + x / 8 + x / (-8) + x / 16 + x / (-16) + x / 97 + x / (-13); // 累加多种商
        i = i + 1; // 计数加一
    } // 结束主循环
    write(sum); // 输出累计商
    return 0; // 正常返回
} // 结束主函数
