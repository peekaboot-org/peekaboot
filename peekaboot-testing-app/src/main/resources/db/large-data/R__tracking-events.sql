-- Profile large-data: a year of other parcels' events around the one V7 seeds.
-- Flyway runs this again after a change, so it replaces what it wrote before.
DELETE FROM tracking_event WHERE parcel_number <> 'PB-4711-2093';

-- Sorted by time, so the table holds the parcels mixed, as one written while they travel.
INSERT INTO tracking_event (parcel_number, status, location, happened_at)
SELECT 'PB-' || lpad((parcel.number / 10000)::text, 4, '0') || '-' || lpad((parcel.number % 10000)::text, 4, '0'),
       step.status,
       CASE step.place
           WHEN 'origin' THEN city.towns[1 + parcel.id % 14]
           WHEN 'destination' THEN city.towns[1 + parcel.id % 11]
           ELSE city.hubs[1 + parcel.id % 5]
       END,
       TIMESTAMPTZ '2026-01-01 00:00:00+00' + parcel.id * INTERVAL '340 days' / ${parcels}
           + step.after + (parcel.id % 89) * INTERVAL '1 minute' AS happened_at
FROM (
    -- The odd multiplier gives every parcel a number of its own, scattered over all eight digits.
    SELECT id, (id * 7368787 + 1234567) % 100000000 AS number FROM generate_series(1::bigint, ${parcels}) AS id
) AS parcel
CROSS JOIN (
    SELECT ARRAY['Hamburg', 'Berlin', 'Munich', 'Cologne', 'Frankfurt', 'Stuttgart', 'Dresden', 'Bremen', 'Freiburg',
               'Rostock', 'Mainz', 'Kiel', 'Augsburg', 'Erfurt'] AS towns,
           ARRAY['Nuremberg', 'Hanover', 'Kassel', 'Leipzig', 'Dortmund'] AS hubs
) AS city
CROSS JOIN (VALUES
    ('Label created', 'origin', INTERVAL '0 hours'),
    ('Picked up', 'origin', INTERVAL '5 hours'),
    ('Arrived at sorting center', 'hub', INTERVAL '11 hours'),
    ('Departed sorting center', 'hub', INTERVAL '15 hours'),
    ('Out for delivery', 'destination', INTERVAL '26 hours'),
    ('Delivered', 'destination', INTERVAL '30 hours')
) AS step (status, place, after)
WHERE parcel.number <> 47112093
ORDER BY happened_at;

ANALYZE tracking_event;
