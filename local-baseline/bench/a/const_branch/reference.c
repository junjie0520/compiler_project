int read(void); // 声明读取函数
int write(int); // 声明输出函数
int main0(void) { // 主函数入口
    int n = read(); // 读取外层次数
    int outer = 0; // 外层循环变量
    int total = 0; // 累计总和
    int j = 0; // 内层循环变量
    int sum = 0; // 内层局部和
    while (outer < n) { // 外层循环
        j = 0; // 重置内层计数
        sum = 0; // 重置内层和
        while (j < 2000) { // 内层固定循环
            if (7 * 6 + 1 > 40) { // 局部常量条件
                sum = sum + j; // 累加当前下标
            } else { // 常量假分支
                write(-1); // 不应执行的副作用
                sum = sum - j; // 假分支更新和
            } // 结束条件
            j = j + 1; // 内层计数加一
        } // 结束内层循环
        total = total + sum; // 累加内层结果
        outer = outer + 1; // 外层计数加一
    } // 结束外层循环
    write(total); // 输出最终结果
    return 0; // 正常返回
} // 结束主函数
