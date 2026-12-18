int read(void);
int write(int);

int main0(void) {
    int group_size = read();
    int queries = read();
    int seed = read();
    int graph[8192][4];
    int distance[8192];
    int queue[8192];
    int n = group_size * 2;
    int i = 0;
    int local_index = 0;
    int group_start = 0;
    int q = 0;
    int head = 0;
    int tail = 0;
    int u = 0;
    int v = 0;
    int edge = 0;
    int total = 0;
    int longest = 0;
    int checksum = 0;
    if (group_size == 0) {
        write(0);
        write(0);
        write(0);
        return 0;
    }
    while (i < n) {
        local_index = i % group_size;
        group_start = i - local_index;
        graph[i][0] = group_start + (local_index + 1) % group_size;
        graph[i][1] = group_start + (local_index * 3 + seed) % group_size;
        graph[i][2] = group_start + (local_index * 5 + 7) % group_size;
        graph[i][3] = group_start + (local_index * 11 + 17) % group_size;
        i = i + 1;
    }
    while (q < queries) {
        i = 0;
        while (i < n) {
            distance[i] = -1;
            i = i + 1;
        }
        u = (q * 97 + seed) % n;
        distance[u] = 0;
        queue[0] = u;
        head = 0;
        tail = 1;
        while (head < tail) {
            u = queue[head];
            head = head + 1;
            edge = 0;
            while (edge < 4) {
                v = graph[u][edge];
                if (distance[v] < 0) {
                    distance[v] = distance[u] + 1;
                    queue[tail] = v;
                    tail = tail + 1;
                }
                edge = edge + 1;
            }
        }
        total = total + tail;
        i = 0;
        while (i < n) {
            if (distance[i] > longest) {
                longest = distance[i];
            }
            checksum = (checksum + (distance[i] + 1) * (i + 1)) % 1000003;
            i = i + 1;
        }
        q = q + 1;
    }
    write(total);
    write(longest);
    write(checksum);
    return 0;
}
