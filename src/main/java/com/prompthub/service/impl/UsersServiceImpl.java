package com.prompthub.service.impl;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.extension.service.impl.ServiceImpl;
import com.prompthub.entity.Users;
import com.prompthub.mapper.UsersMapper;
import com.prompthub.service.UsersService;
import org.springframework.stereotype.Service;

@Service
public class UsersServiceImpl extends ServiceImpl<UsersMapper, Users> implements UsersService {

    @Override
    public Users login(String username, String passwordHash) {
        LambdaQueryWrapper<Users> queryWrapper = new LambdaQueryWrapper<>();
        queryWrapper.eq(Users::getUsername, username)
                    .eq(Users::getPasswordHash, passwordHash);
        return getOne(queryWrapper);
    }
}
