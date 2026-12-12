#include "label.h"
#include <assert.h>
#include <string.h>

int main(void) {
    char out[64];
    warehouse_label(0, out);
    assert(strcmp(out, "NORTH-17/00000") == 0);
    warehouse_label(391, out);
    assert(strcmp(out, "NORTH-17/00391") == 0);
    warehouse_label(99999, out);
    assert(strcmp(out, "NORTH-17/99999") == 0);
}
