package com.tpcoworkhub.service;

import com.baomidou.mybatisplus.extension.service.IService;
import com.tpcoworkhub.entity.Users;

public interface UsersService extends IService<Users> {

    /**
     * 用户登录
     * @param username 用户名
     * @param passwordHash 密码哈希
     * @return 登录结果
     */
    Users login(String username, String passwordHash);
}
