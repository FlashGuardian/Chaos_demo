# Chaos Demo – Order / Inventory / Payment

Hiện có: PostgreSQL, Inventory Service (8081), Payment Service (8082).

    docker compose up -d --build
    docker compose ps
    docker compose down -v    # dừng và xoá dữ liệu

Mọi request mang header `X-Correlation-Id` (tự sinh nếu client không gửi), có trong log và response.
