create table reservations (
    reference varchar(32) primary key,
    seats integer not null check (seats between 1 and 6)
);
