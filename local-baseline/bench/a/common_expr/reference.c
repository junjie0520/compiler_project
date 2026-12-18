int read(void); // 声明读取函数
int write(int); // 声明输出函数
int main0(void) { // 主函数入口
    int n = read(); // 读取迭代次数
    int x = read(); // 读取初始x
    int y = read(); // 读取初始y
    int i = 0; // 循环计数
    int acc = 0; // 累计校验值
    int p = 0; // 临时乘积p
    int q = 0; // 临时乘积q
    x = x % 97; // 归一化x到小数
    y = y % 89; // 归一化y到小数
    while (i < n) { // 主循环
        p = x * y; // 计算一次乘积
        q = y * x; // 交换顺序乘积
        acc = acc + p + q; // 累加两个乘积
        if (acc >= 100003) { // 控制累计上界
            acc = acc - 100003; // 减去模数
        } // 结束上界判断
        x = x + 13; // 推进x状态
        if (x >= 97) { // 检查x越界
            x = x - 97; // 回绕x
        } // 结束x回绕
        y = y + 17; // 推进y状态
        if (y >= 89) { // 检查y越界
            y = y - 89; // 回绕y
        } // 结束y回绕
        i = i + 1; // 计数加一
    } // 结束主循环
    write(acc); // 输出累计值
    return 0; // 正常返回
} // 结束主函数
