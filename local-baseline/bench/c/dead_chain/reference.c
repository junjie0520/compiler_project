int read(void);
int write(int);

int main0(void) {
    int n = read();
    int seed = read();
    int i = 0;
    int sum = 0;
    while (i < n) {
        ((i % 311) * 123 + 7) * 17 + 11;
        sum = sum + (seed * 3 + 1) * (i % 17);
        i = i + 1;
    }
    write(sum);
    return 0;
}
