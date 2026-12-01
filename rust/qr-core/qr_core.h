#ifndef QR_CORE_H
#define QR_CORE_H

#ifdef __cplusplus
extern "C" {
#endif

char *qr_parse_payload(const char *input);
void qr_free_string(char *value);

#ifdef __cplusplus
}
#endif

#endif
