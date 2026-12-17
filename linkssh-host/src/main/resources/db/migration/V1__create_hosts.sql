CREATE TABLE hosts
(
    id                   TEXT    NOT NULL
        PRIMARY KEY
        CHECK (length(id) = 36),

    display_name         TEXT    NOT NULL
        CHECK (length(trim(display_name)) > 0),

    hostname             TEXT    NOT NULL
        CHECK (length(trim(hostname)) > 0),

    port                 INTEGER NOT NULL
        CHECK (port BETWEEN 1 AND 65535),

    username             TEXT    NOT NULL
        CHECK (length(trim(username)) > 0),

    credential_reference TEXT
        CHECK (credential_reference IS NULL OR length(credential_reference) = 36),

    host_key_algorithm TEXT,
    host_key_fingerprint TEXT,

    CHECK (
        (host_key_algorithm IS NULL AND host_key_fingerprint IS NULL)
        OR (
            host_key_algorithm IS NOT NULL AND length(trim(host_key_algorithm)) > 0
            AND host_key_fingerprint IS NOT NULL
            AND length(host_key_fingerprint) = 50
            AND substr(host_key_fingerprint, 1, 7) = 'SHA256:'
        )
    )
) STRICT;
