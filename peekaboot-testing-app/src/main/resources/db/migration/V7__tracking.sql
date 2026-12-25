CREATE TABLE tracking_event (
    id BIGSERIAL PRIMARY KEY,
    parcel_number VARCHAR(20) NOT NULL,
    status VARCHAR(40) NOT NULL,
    location VARCHAR(60) NOT NULL,
    happened_at TIMESTAMP WITH TIME ZONE NOT NULL
);

INSERT INTO tracking_event (parcel_number, status, location, happened_at) VALUES
    ('PB-4711-2093', 'Label created', 'Hamburg', '2026-12-14 15:12:00+00'),
    ('PB-4711-2093', 'Picked up', 'Hamburg', '2026-12-15 09:47:00+00'),
    ('PB-4711-2093', 'Arrived at sorting center', 'Nuremberg', '2026-12-15 18:04:00+00'),
    ('PB-4711-2093', 'Departed sorting center', 'Nuremberg', '2026-12-15 21:30:00+00'),
    ('PB-4711-2093', 'Out for delivery', 'Munich', '2026-12-16 06:55:00+00'),
    ('PB-4711-2093', 'Delivered', 'Munich', '2026-12-16 10:41:00+00');
