package com.example.room

import android.app.Activity
import android.os.Bundle
import android.util.Log
import android.widget.TextView
import androidx.room.Room

class MainActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val database = Room.databaseBuilder(this, AppDatabase::class.java, "notes.db")
            .allowMainThreadQueries()
            .build()
        database.notes().insert(Note(text = "Written by an app built with JeKa"))
        val count = database.notes().count()
        Log.i("Room", "$count note(s) in the database")
        setContentView(TextView(this).apply { text = "$count note(s) in the database"; textSize = 20f })
    }
}
