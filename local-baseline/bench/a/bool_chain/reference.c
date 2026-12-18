int read(void); // 声明读取函数
int write(int); // 声明输出函数
int main0(void) { // 主函数入口
    int n = read(); // 读取迭代次数
    int half = n / 2; // 计算半程阈值
    int i = 0; // 循环计数
    int sum = 0; // 累计校验值
    int a = 0; // 比较标志a
    int b = 0; // 比较标志b
    int c = 0; // 比较标志c
    while (i < n) { // 主循环
        a = i < half; // 比较转整数a
        b = i * 3 > n; // 比较转整数b
        c = i + 7 <= n; // 比较转整数c
        if (a) { // 依据a分支
            sum = sum + b + c; // 真分支累加
        } else { // 假分支
            sum = sum + c - b; // 假分支累加
        } // 结束分支
        sum = sum + a + b + c; // 校验和加入三标志
        i = i + 1; // 计数加一
    } // 结束主循环
    write(sum); // 输出累计值
    return 0; // 正常返回
} // 结束主函数
