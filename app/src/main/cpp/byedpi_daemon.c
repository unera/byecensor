/*
 * ByeDPI's main() has a --daemon path, and bionic has no daemon(): the symbol would stay
 * unresolved at link time even though the flag is never passed. The stub keeps the link honest —
 * calling it would fail, which is exactly the answer on Android.
 */
int daemon(int nochdir, int noclose) {
    (void)nochdir;
    (void)noclose;
    return -1;
}
