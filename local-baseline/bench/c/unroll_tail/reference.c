int read(void);
int write(int);

int main0(void) {
    int n = read();
    int i = 0;
    int sum = 0;
    int dependent = 0;
    while (i < n) {
        sum = sum + i % 17;
        dependent = dependent + sum % 3;
        i = i + 1;
    }
    write(sum);
    write(dependent);
    return 0;
}
