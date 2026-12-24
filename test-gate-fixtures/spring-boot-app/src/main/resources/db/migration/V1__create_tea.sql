create table tea (
    id          bigint primary key,
    name        varchar(80) not null,
    kind        varchar(20) not null,
    price_cents int         not null,
    stock       int         not null
);
