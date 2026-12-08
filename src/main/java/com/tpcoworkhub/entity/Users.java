package com.tpcoworkhub.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("users")
public class Users {

    @TableId(type = IdType.ASSIGN_UUID)
    private String id;

    private String username;

    private String passwordHash;

    private String role;

    private String displayName;

    private String department;

    private Long createdAt;

    private Long updatedAt;
}
