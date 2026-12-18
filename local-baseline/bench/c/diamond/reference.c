int read(void);
int write(int);

int main0(void) {
    int n = read();
    int i = 0;
    int x = 0;
    int sum = 0;
    while (i < n) {
        if (i % 4 < 2) {
            if (0) {
                x = 90;
            } else {
                x = i % 17;
            }
        } else {
            x = i % 13;
        }
        sum = sum + x;
        i = i + 1;
    }
    write(sum);
    return 0;
}
