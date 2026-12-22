-- Owner N has pet N for N in 1001..6000. Apply after the app has created its schema.
INSERT INTO owners (id, first_name, last_name, address, city, telephone)
SELECT n, 'Visit', 'Target' || n, '1 Benchmark Way', 'Madison', '6085550000'
FROM generate_series(1001, 6000) AS n;

INSERT INTO pets (id, name, birth_date, type_id, owner_id)
SELECT n, 'Pet' || n, DATE '2020-01-01', 1, n
FROM generate_series(1001, 6000) AS n;

-- Explicit ids do not advance identity sequences, so move them past the seeded rows.
SELECT setval(pg_get_serial_sequence('owners', 'id'), (SELECT max(id) FROM owners));
SELECT setval(pg_get_serial_sequence('pets', 'id'), (SELECT max(id) FROM pets));
