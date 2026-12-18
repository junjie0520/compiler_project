declare i32 @read()
declare i32 @write(i32)
declare i32 @__spl_pow(i32, i32)


define i32 @main0() {
entry:
  %t0 = call i32 @read()
  %t1 = call i32 @read()
  br label %bb0
bb0:
  %t2 = phi i32 [ %t1, %entry ], [ %t11, %bb1 ]
  %t3 = phi i32 [ 0, %entry ], [ %t14, %bb1 ]
  %t4 = phi i32 [ 0, %entry ], [ %t13, %bb1 ]
  %t5 = icmp slt i32 %t3, %t0
  %t6 = zext i1 %t5 to i32
  %t7 = icmp ne i32 %t6, 0
  br i1 %t7, label %bb1, label %bb2
bb1:
  %t8 = mul i32 %t2, 17
  %t9 = srem i32 %t3, 97
  %t10 = add i32 %t8, %t9
  %t11 = srem i32 %t10, 100003
  %t12 = add i32 %t4, %t11
  %t13 = srem i32 %t12, 100003
  %t14 = add i32 %t3, 1
  br label %bb0
bb2:
  %t15 = call i32 @write(i32 %t4)
  ret i32 0
}

