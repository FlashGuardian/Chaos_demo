# Chaos Demo – Order / Inventory / Payment

Bước 1: PostgreSQL + Inventory Service.

    docker compose up -d --build
    curl localhost:8081/products
    docker compose down -v    # dừng và xoá dữ liệu
