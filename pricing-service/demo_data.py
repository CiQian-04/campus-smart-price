"""Reproducible synthetic transactions. The price assumptions are not real market data."""
import argparse
import csv
import random
from datetime import date, timedelta
from math import exp
from pathlib import Path

CAMPUSES = ("马尾校区", "连江校区")
# Title, description, reference retail price. Column order matches the local thumbnails.
CATALOG = {
    1: [("高等数学 · 微积分基础", "包含极限、导数和积分，适合理工科大一复习。", 58),
        ("数据结构与算法教材", "覆盖线性表、树和图，适合课程复习。", 69),
        ("大学英语综合练习册", "阅读与写作专项练习，附参考答案。", 42),
        ("Python 程序设计入门", "包含基础语法和编程练习，适合零基础自学。", 79)],
    2: [("蓝白配色机械键盘", "紧凑布局，按键回弹正常，附连接线。", 259),
        ("黑色静音无线鼠标", "左右键和滚轮正常，适合自习室使用。", 99),
        ("米白色头戴式蓝牙耳机", "可调节头梁，双耳发声正常，附充电线。", 369),
        ("10.9 英寸学习平板 128GB", "触控灵敏，适合记笔记、看网课，附充电器。", 2199)],
    3: [("薄款 LED 折叠台灯", "白色可调节灯臂，三档亮度，适合宿舍书桌。", 85),
        ("薄荷绿保温杯 480ml", "单手开盖，带锁扣，内胆干净。", 79),
        ("浅绿色桌面小风扇", "三档风速，USB 供电，可调俯仰角度。", 59),
        ("藏蓝色双肩电脑包", "内有独立电脑夹层，两侧带水杯袋。", 159)],
    4: [("轻量羽毛球拍", "单拍，球线完整，手柄已缠防滑带。", 199),
        ("室外训练篮球 7 号", "标准尺寸，适合水泥地球场，气密性良好。", 139),
        ("紫色防滑瑜伽垫", "厚度 8mm，附收纳带，可用于宿舍拉伸。", 89),
        ("橄榄绿双人露营帐篷", "网纱透气，配套撑杆和收纳袋齐全。", 399)],
    5: [("原木色三层小书架", "可放教材与收纳盒，支持拆装，建议两人搬运。", 159),
        ("灰色网面人体工学椅", "带头枕和扶手，高度可调，滚轮顺畅。", 499),
        ("竹制折叠床上桌", "桌脚可收起，适合放笔记本电脑。", 89),
        ("奶白色三层收纳推车", "自带万向轮，适合宿舍床边收纳。", 109)]
}


def simulate_price(rng, row, month):
    category = row["category_id"]
    grade = row["condition_lvl"]
    # Assumptions for bargaining, condition, accessory loss, warranty and seasonality.
    ratio = (.89, .76, .60, .45, .29)[grade-1]
    ratio *= (.82, 1.02, .91, .96, .86)[category-1]
    ratio *= exp(-(.50, .65, .58, .46, .38)[category-1] * row["used_months"]/12)
    if category != 1:
        ratio *= (.74, .88, 1)[row["accessories"]]
    if category == 2:
        ratio *= 1.06 if row["in_warranty"] else 1
        ratio *= 1.04 if row.get("brand") else 1
    if category == 1 and month in (2, 3, 9, 10):
        ratio *= 1.10
    if month in (5, 6, 7):
        ratio *= .91
    return round(row["original_price"] * min(.98, ratio*rng.lognormvariate(0,.095)), 2)


def transactions(seed=20261214):
    rng = random.Random(seed)
    for day in range(365):
        published = date(2025,12,1)+timedelta(days=day)
        for category, items in CATALOG.items():
            for n in range(6):
                title, description, retail = rng.choice(items)
                grade = rng.choices(range(1,6), weights=[12,30,32,18,8])[0]
                months = 0 if grade==1 else rng.randint(1,(12,30,20,24,36)[category-1])
                # Include high-value devices absent from this week's listings.
                if category==2 and rng.random()<.2:
                    title, description, retail = "轻薄笔记本电脑", "用于课程设计，屏幕显示正常。", 5599
                row = dict(sample_id=f"campus-v2-{day}-{category}-{n}", sample_source="synthetic",
                           published_at=published, category_id=category, condition_lvl=grade,
                           original_price=round(retail*rng.uniform(.58,1.65),2), used_months=months,
                           accessories=2 if category==1 else rng.choice([0,1,2,2,2]),
                           in_warranty=category==2 and months<12 and rng.random()<.65,
                           brand=rng.choice(["", "", "联想", "小米", "华为"]) if category==2 else "",
                           campus=rng.choice(CAMPUSES), title=title, description=description,
                           has_photo=rng.random()<.8)
                row["deal_price"]=simulate_price(rng,row,published.month)
                yield row


if __name__ == "__main__":
    parser=argparse.ArgumentParser()
    parser.add_argument("--out",type=Path,default=Path("data/campus-v2.csv"))
    args=parser.parse_args()
    args.out.parent.mkdir(parents=True,exist_ok=True)
    records=list(transactions())
    with args.out.open("w",newline="",encoding="utf-8") as output:
        writer=csv.DictWriter(output,fieldnames=list(records[0]))
        writer.writeheader()
        writer.writerows(records)
    print(f"{len(records)} synthetic transactions -> {args.out}")
