int read(void);
int write(int);

int main0(void) {
    int n = read();
    int rounds = read();
    int a[32768];
    int i = 0;
    int r = 0;
    int sum = 0;
    while (i < n) {
        a[i * 4 + 3] = i % 19 - 9;
        i = i + 1;
    }
    while (r < rounds) {
        i = 0;
        while (i < n) {
            sum = sum + a[i * 4 + 3];
            i = i + 1;
        }
        r = r + 1;
    }
    write(sum);
    return 0;
}
