int read(void);
int write(int);

int spl_pow(int a, int b) {
    int result = 1;
    if (b < 0) {
        return 0;
    }
    while (b) {
        if (b & 1) {
            result = result * a;
        }
        a = a * a;
        b = b >> 1;
    }
    return result;
}

int prime_total;

int gcd(int a, int b) {
    int t = 0;
    if (a < 0) {
        a = -a;
    }
    if (b < 0) {
        b = -b;
    }
    while (b != 0) {
        t = a % b;
        a = b;
        b = t;
    }
    return a;
}

int build_sieve(int limit, int composite[100001], int prefix[100001]) {
    int i = 0;
    int j = 0;
    int count = 0;
    while (i <= limit) {
        composite[i] = 0;
        prefix[i] = 0;
        i = i + 1;
    }
    i = 2;
    while (i * i <= limit) {
        if (composite[i] == 0) {
            j = i * i;
            while (j <= limit) {
                composite[j] = 1;
                j = j + i;
            }
        }
        i = i + 1;
    }
    prime_total = 0;
    i = 2;
    while (i <= limit) {
        if (composite[i] == 0) {
            count = count + 1;
            prime_total = prime_total + i;
        }
        prefix[i] = count;
        i = i + 1;
    }
    return count;
}

int main0(void) {
    int limit = read();
    int queries = read();
    int pairs = read();
    int state = read();
    int composite[100001];
    int prefix[100001];
    int i = 0;
    int q = 0;
    int p = 0;
    int count = 0;
    int checksum = 0;
    int left = 0;
    int right = 0;
    int tmp = 0;
    int a = 0;
    int b = 0;
    int g = 0;
    int l = 0;
    int gcd_sum = 0;
    int lcm_checksum = 0;
    int pair_total = 0;
    int x = 0;
    int e = 0;
    int power_sum = 0;
    int mean = 0;
    int remainder = 0;
    if (limit < 2) {
        write(0);
        write(0);
        write(0);
        write(0);
        write(0);
        write(0);
        write(0);
        write(0);
        return 0;
    }
    if (limit > 100000) {
        limit = 100000;
    }
    count = build_sieve(limit, composite, prefix);
    while (q < queries) {
        state = (state * 75 + 74) % 65521;
        left = 2 + state % (limit - 1);
        state = (state * 75 + 74) % 65521;
        right = 2 + state % (limit - 1);
        if (left > right) {
            tmp = left;
            left = right;
            right = tmp;
        }
        checksum = (checksum + (prefix[right] - prefix[left - 1]) * (q + 1)) % 1000003;
        q = q + 1;
    }
    while (p < pairs) {
        state = (state * 75 + 74) % 65521;
        a = state % 2001 - 1000;
        state = (state * 75 + 74) % 65521;
        b = state % 2001 - 1000;
        g = gcd(a, b);
        gcd_sum = gcd_sum + g;
        if (g == 0) {
            l = 0;
        } else {
            l = (a / g) * b;
        }
        if (l < 0) {
            l = -l;
        }
        lcm_checksum = (lcm_checksum + l) % 1000003;
        pair_total = pair_total + a;
        p = p + 1;
    }
    i = 0;
    while (i < 8) {
        state = (state * 75 + 74) % 65521;
        x = state % 13 + 1;
        e = i % 5 + 1;
        power_sum = (power_sum + spl_pow(x, e)) % 1000003;
        i = i + 1;
    }
    if (pairs > 0) {
        mean = pair_total / pairs;
        remainder = pair_total % 1000;
    }
    write(count);
    write(prime_total);
    write(checksum);
    write(gcd_sum);
    write(lcm_checksum);
    write(power_sum);
    write(mean);
    write(remainder);
    return 0;
}
