int read(void);
int write(int);

int main0(void) {
    int rounds = read();
    int a[48][48];
    int b[48][48];
    int i = 0;
    int j = 0;
    int k = 0;
    int r = 0;
    int sum = 0;
    while (i < 48) {
        j = 0;
        while (j < 48) {
            a[i][j] = (i + j) % 7;
            b[i][j] = (3 * i + j) % 11;
            j = j + 1;
        }
        i = i + 1;
    }
    while (r < rounds) {
        i = 0;
        while (i < 48) {
            j = 0;
            while (j < 48) {
                k = 0;
                while (k < 48) {
                    sum = sum + a[i][k] * b[k][j];
                    k = k + 1;
                }
                j = j + 1;
            }
            i = i + 1;
        }
        r = r + 1;
    }
    write(sum);
    return 0;
}
