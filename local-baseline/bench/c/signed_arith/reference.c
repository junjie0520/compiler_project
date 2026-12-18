int read(void);
int write(int);

int main0(void) {
    int n = read();
    int seed = read();
    int i = 0;
    int x = 0;
    int sum = 0;
    while (i < n) {
        x = i % 1009 - seed;
        sum = sum + x / 7 + x % (-13);
        i = i + 1;
    }
    write(sum);
    return 0;
}
