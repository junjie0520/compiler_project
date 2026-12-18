int read(void);
int write(int);

int range_sum(int tree[65536], int n, int left, int right) {
    int result = 0;
    left = left + n;
    right = right + n;
    while (left <= right) {
        if (left % 2 != 0) {
            result = result + tree[left];
            left = left + 1;
        }
        if (right % 2 == 0) {
            result = result + tree[right];
            right = right - 1;
        }
        left = left / 2;
        right = right / 2;
    }
    return result;
}

int point_update(int tree[65536], int n, int index, int value) {
    int node = index + n;
    tree[node] = value;
    node = node / 2;
    while (node > 0) {
        tree[node] = tree[node * 2] + tree[node * 2 + 1];
        node = node / 2;
    }
    return 0;
}

int main0(void) {
    int n = read();
    int operations = read();
    int state = read();
    int tree[65536];
    int i = 0;
    int op = 0;
    int pos = 0;
    int other = 0;
    int tmp = 0;
    int checksum = 0;
    int count = 0;
    if (n == 0) {
        write(0);
        write(0);
        write(0);
        return 0;
    }
    while (i < n) {
        state = (state * 75 + 74) % 65521;
        tree[n + i] = state % 201 - 100;
        i = i + 1;
    }
    i = n - 1;
    while (i > 0) {
        tree[i] = tree[i * 2] + tree[i * 2 + 1];
        i = i - 1;
    }
    while (op < operations) {
        state = (state * 75 + 74) % 65521;
        pos = state % n;
        state = (state * 75 + 74) % 65521;
        if (state % 3 == 0) {
            point_update(tree, n, pos, state % 201 - 100);
        } else {
            other = state % n;
            if (other < pos) {
                tmp = other;
                other = pos;
                pos = tmp;
            }
            checksum = (checksum + range_sum(tree, n, pos, other)) % 1000003;
            if (checksum < 0) {
                checksum = checksum + 1000003;
            }
            count = count + 1;
        }
        op = op + 1;
    }
    write(count);
    write(tree[1]);
    write(checksum);
    return 0;
}
