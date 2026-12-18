int read(void);
int write(int);

int main0(void) {
    int n = read();
    int flag = read();
    int i = 0;
    int sum = 0;
    while (i < n) {
        if (flag > 0) {
            if (flag != 1) {
                if (flag > 2) {
                }
            }
        }
        sum = sum + i % 11;
        i = i + 1;
    }
    write(sum);
    return 0;
}
