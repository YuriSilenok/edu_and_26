"""Запуск сервера тренажёра.

    python run.py           # uvicorn main:app на 0.0.0.0:4499
"""
import uvicorn

if __name__ == "__main__":
    uvicorn.run(
        "main:app",
        host="0.0.0.0",
        port=4499,
        reload=False,
    )