declare i32 @write(i32)

%struct.Pair = type { i32, [4 x i32] }

@pair = global %struct.Pair zeroinitializer
define i32 @fill(i32 %p0) {
entry:
  %t0 = alloca i32
  store i32 %p0, ptr %t0
  %t1 = load i32, ptr %t0
  %t2 = getelementptr %struct.Pair, ptr @pair, i32 0, i32 1
  br label %bb0
bb0:
  %t3 = phi i32 [ 0, %entry ], [ %t6, %bb1 ]
  %t4 = icmp slt i32 %t3, %t1
  br i1 %t4, label %bb1, label %bb2
bb1:
  %t5 = getelementptr [4 x i32], ptr %t2, i32 0, i32 %t3
  store i32 %t3, ptr %t5
  %t6 = add i32 %t3, 1
  br label %bb0
bb2:
  %t7 = call i32 @write(i32 %t3)
  ret i32 %t7
}

define %struct.Pair @zeroPair() {
entry:
  ret %struct.Pair zeroinitializer
}

define void @noOp() {
entry:
  ret void
}

define i32 @main0() {
entry:
  call void @noOp()
  %t0 = call %struct.Pair @zeroPair()
  %t1 = sub i32 8, 2
  %t2 = mul i32 %t1, 3
  %t3 = sdiv i32 %t2, 2
  %t4 = srem i32 %t3, 6
  %t5 = icmp eq i32 %t4, 0
  %t6 = zext i1 %t5 to i32
  %t7 = add i32 %t4, %t6
  %t8 = call i32 @fill(i32 %t7)
  ret i32 0
}

